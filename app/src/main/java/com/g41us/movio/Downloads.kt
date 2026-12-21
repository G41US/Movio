package com.g41us.movio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Scheduler
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.launch

/** What a download is, kept inside the download request itself. */
data class DownloadInfo(val title: Title, val season: Int, val episode: Int, val headers: Map<String, String>, val subtitle: String?) {
    val label get() = if (title.kind == Kind.TV) "${title.name} · S$season E$episode" else title.name

    fun toBytes(): ByteArray = JSONObject()
        .put("id", title.id).put("kind", title.kind.name).put("name", title.name)
        .put("poster", title.poster ?: "").put("backdrop", title.backdrop ?: "").put("year", title.year ?: "")
        .put("s", season).put("e", episode).put("sub", subtitle ?: "")
        .put("headers", JSONObject(headers as Map<*, *>))
        .toString().toByteArray()

    companion object {
        fun from(bytes: ByteArray): DownloadInfo? = try {
            val o = JSONObject(String(bytes))
            val h = o.optJSONObject("headers")
            DownloadInfo(
                Title(o.getInt("id"), Kind.valueOf(o.getString("kind")), o.getString("name"), "",
                    o.optString("poster").ifBlank { null }, o.optString("backdrop").ifBlank { null }, o.optString("year").ifBlank { null }, 0.0),
                o.optInt("s", 1), o.optInt("e", 1),
                h?.keys()?.asSequence()?.associateWith { h.getString(it) } ?: emptyMap(),
                o.optString("sub").ifBlank { null },
            )
        } catch (_: Exception) { null }
    }
}

@OptIn(UnstableApi::class)
object Downloads {
    private const val CHANNEL = "downloads"
    @Volatile private var manager: DownloadManager? = null
    private lateinit var cache: SimpleCache
    private val hostHeaders = ConcurrentHashMap<String, Map<String, String>>()
    private val io = Executors.newSingleThreadExecutor()

    @Synchronized
    fun manager(context: Context): DownloadManager {
        manager?.let { return it }
        val app = context.applicationContext
        val db = StandaloneDatabaseProvider(app)
        cache = SimpleCache(File(app.getExternalFilesDir(null) ?: app.filesDir, "downloads"), NoOpCacheEvictor(), db)
        // Downloads get their own threads. Sharing the one-thread `io` made an HLS download wait on its own segment
        // jobs queued behind it on that same thread, so every download sat "waiting" forever.
        val m = DownloadManager(app, db, cache, httpFactory(), Executors.newFixedThreadPool(4)).apply {
            maxParallelDownloads = 2
            // No "needs network" check: some TV boxes on cable never report their connection as working, so downloads sat at 0%.
            requirements = androidx.media3.exoplayer.scheduler.Requirements(0)
        }
        // Each stream needs the headers its source expects; remember them per host.
        m.downloadIndex.getDownloads().use { c ->
            while (c.moveToNext()) remember(c.download.request)
        }
        manager = m
        return m
    }

    private fun remember(r: DownloadRequest) {
        val info = DownloadInfo.from(r.data) ?: return
        r.uri.host?.let { hostHeaders[it] = info.headers }
    }

    private fun httpFactory(): DataSource.Factory = ResolvingDataSource.Factory(
        DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000)
    ) { spec ->
        val h = spec.uri.host?.let { hostHeaders[it] } ?: hostHeaders.values.firstOrNull()
        if (h == null) spec else spec.withAdditionalHeaders(h)
    }

    /** Offline player data: everything comes from the download cache. */
    fun offlineFactory(context: Context): DataSource.Factory {
        manager(context)
        return CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(httpFactory()).setCacheWriteDataSinkFactory(null)
    }

    fun all(context: Context): List<Download> {
        val m = manager(context)
        val out = mutableListOf<Download>()
        m.downloadIndex.getDownloads().use { c -> while (c.moveToNext()) c.download.takeIf { it.state != Download.STATE_REMOVING }?.let(out::add) }
        return out.sortedByDescending { it.startTimeMs }
    }

    fun find(context: Context, id: String): Download? = manager(context).downloadIndex.getDownload(id)

    fun idFor(t: Title, s: Int, e: Int) = if (t.kind == Kind.TV) "${t.key}:$s:$e" else t.key

    fun remove(context: Context, id: String) {
        cancelled[id] = System.nanoTime()
        runCatching { manager(context).removeDownload(id) }   // straight away, even if the download service isn't running
        runCatching { DownloadService.sendRemoveDownload(context, MovioDownloadService::class.java, id, false) }
        File(context.filesDir, "subs/${id.replace(':', '_')}.vtt").delete()
    }

    /** Downloads you stopped: a season still being queued skips them, and one still being found doesn't start. */
    private val cancelled = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** Being found or set up (not yet in the download list): Stop has to reach these too. */
    private val pending = java.util.Collections.synchronizedSet(HashSet<String>())
    /** Stopped after [since]? */
    private fun stopped(id: String, since: Long) = (cancelled[id] ?: Long.MIN_VALUE) > since
    private val stoppedSeasons = java.util.Collections.synchronizedSet(HashSet<String>())

    /** True while this title/episode is being found or downloaded (not finished). */
    fun busy(context: Context, id: String) = id in queued || id in pending || find(context, id)?.state.let { it != null && it != Download.STATE_COMPLETED && it != Download.STATE_FAILED && it != Download.STATE_REMOVING }

    /** Stop a season download: what's still coming is dropped; finished episodes stay. */
    fun cancelSeason(context: Context, t: Title, season: Int) {
        stoppedSeasons.add("${t.key}:$season")
        all(context).filter { it.request.id.startsWith("${t.key}:$season:") && it.state != Download.STATE_COMPLETED }.forEach { remove(context, it.request.id) }
        (queued.toList() + pending.toList()).filter { it.startsWith("${t.key}:$season:") }.forEach { cancelled[it] = System.nanoTime() }
    }
    fun seasonBusy(context: Context, t: Title, season: Int) = "${t.key}:$season" in seasonsRunning ||
        (queued.toList() + pending.toList()).any { it.startsWith("${t.key}:$season:") && !stopped(it, Long.MIN_VALUE) } ||
        all(context).any { it.request.id.startsWith("${t.key}:$season:") && it.state != Download.STATE_COMPLETED && it.state != Download.STATE_FAILED && it.state != Download.STATE_REMOVING }
    private val seasonsRunning = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * Starts downloading [url] (HLS or MP4) at up to 720p, with an English subtitle when one is known.
     * Calls back with an error message, or null once the download is queued.
     */
    fun start(context: Context, info: DownloadInfo, url: String, hls: Boolean, subtitleUrl: String?, onDone: (String?) -> Unit) {
        val app = context.applicationContext
        manager(app)
        val id = idFor(info.title, info.season, info.episode)
        if (id !in queued) cancelled.remove(id)   // started from the player: a fresh start
        val began = System.nanoTime()
        pending.add(id)
        val done = { e: String? -> pending.remove(id); onDone(e) }
        url.toUri().host?.let { hostHeaders[it] = info.headers }
        io.execute {
            val sub = subtitleUrl?.let { saveSubtitle(app, id, it, info.headers) }
            val data = info.copy(subtitle = sub).toBytes()
            val item = MediaItem.Builder().setUri(url).setMimeType(if (hls) MimeTypes.APPLICATION_M3U8 else null).build()
            android.os.Handler(app.mainLooper).post {
                if (stopped(id, began)) { done(null); return@post }
                if (!hls) {
                    DownloadService.sendAddDownload(app, MovioDownloadService::class.java,
                        DownloadRequest.Builder(id, url.toUri()).setData(data).build(), false)
                    done(null); return@post
                }
                val params = DefaultTrackSelector.Parameters.Builder(app).setMaxVideoSize(1280, 720).build()
                val helper = DownloadHelper.forMediaItem(item, params, DefaultRenderersFactory(app), httpFactory(), false)
                helper.prepare(object : DownloadHelper.Callback {
                    override fun onPrepared(h: DownloadHelper, tracksInfoAvailable: Boolean) {
                        val request = h.getDownloadRequest(id, data)
                        h.release()
                        if (stopped(id, began)) { done(null); return }   // stopped while it was getting ready
                        DownloadService.sendAddDownload(app, MovioDownloadService::class.java, request, false)
                        done(null)
                    }
                    override fun onPrepareError(h: DownloadHelper, e: IOException) {
                        h.release(); done("Couldn't start the download. Try another source.")
                    }
                })
            }
        }
    }

    private val bg = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private val queued = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * Downloads without opening the player (from a title's page, a whole season, or Smart downloads):
     * finds a clean stream from Club, then the other helper sources, plus a subtitle in your language.
     */
    fun fetch(context: Context, t: Title, season: Int, episode: Int, done: (String?) -> Unit = {}) {
        val app = context.applicationContext
        val id = idFor(t, season, episode)
        val have = find(app, id)
        if (have != null && have.state != Download.STATE_FAILED) { done(null); return }
        if (!queued.add(id)) { done(null); return }
        cancelled.remove(id)
        val began = System.nanoTime()
        bg.launch {
            try {
                val p = (listOf(Sources.first(t.kind, t.year), Sources.second(t.kind, t.year)) + Source.HELPED).distinct().firstNotNullOfOrNull { Source.viaHelper(it, t.kind, t.id, season, episode) }
                if (p == null) { post(app) { done("Couldn't find this one to download. Try again later.") }; return@launch }
                val subs = p.subtitles + runCatching { Subtitles.find(t.kind, t.id, season, episode) }.getOrDefault(emptyList())
                val sub = subs.firstOrNull { it.lang == I18n.subLang } ?: subs.firstOrNull { it.lang == "en" }
                if (stopped(id, began)) return@launch   // stopped while it was being found
                notificationChannel(app)
                post(app) { if (!stopped(id, began)) start(app, DownloadInfo(t, season, episode, p.headers, null), p.url, !Regex("\\.mp4|#mp4").containsMatchIn(p.url), sub?.url, done) }
            } finally { queued.remove(id) }
        }
    }

    /** Every episode of a season, one after another. */
    fun fetchSeason(context: Context, t: Title, season: Int, episodes: List<Int>) {
        val app = context.applicationContext
        val key = "${t.key}:$season"
        stoppedSeasons.remove(key); seasonsRunning.add(key)
        bg.launch {
            try { for (e in episodes) { if (key in stoppedSeasons) break; fetch(app, t, season, e); kotlinx.coroutines.delay(1500) } }
            finally { seasonsRunning.remove(key) }
        }
    }

    /** Smart downloads: you finished an episode → its download goes, the next one comes down. */
    fun finished(context: Context, t: Title, season: Int, episode: Int, next: Pair<Int, Int>?) {
        if (t.kind != Kind.TV || !Store.get(context).smartDownloads) return
        val id = idFor(t, season, episode)
        if (find(context, id)?.state != Download.STATE_COMPLETED) return
        remove(context, id)
        next?.let { (s, e) -> fetch(context, t, s, e) }
    }

    private fun post(app: Context, f: () -> Unit) = android.os.Handler(app.mainLooper).post(f)

    private fun saveSubtitle(context: Context, id: String, url: String, headers: Map<String, String>): String? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        val text = c.inputStream.bufferedReader().use { it.readText() }
        c.disconnect()
        val vtt = if (text.trimStart().startsWith("WEBVTT")) text else SubtitleSync.srtToVtt(text)
        File(context.filesDir, "subs").mkdirs()
        File(context.filesDir, "subs/${id.replace(':', '_')}.vtt").apply { writeText(vtt) }.absolutePath
    } catch (_: Exception) { null }

    fun notificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            context.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
        }
    }

    fun helper(context: Context) = DownloadNotificationHelper(context, CHANNEL)
}

@OptIn(UnstableApi::class)
class MovioDownloadService : DownloadService(7, DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL, "downloads", R.string.downloads, 0) {
    override fun getDownloadManager(): DownloadManager = Downloads.manager(this)
    override fun getScheduler(): Scheduler? = null
    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification =
        Downloads.helper(this).buildProgressNotification(this, R.drawable.ic_download, null, null, downloads, notMetRequirements)
}
