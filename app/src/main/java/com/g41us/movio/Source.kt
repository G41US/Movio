package com.g41us.movio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class Subtitle(val label: String, val lang: String, val url: String, val srt: Boolean = url.endsWith(".srt"))
data class MediaOption(val url: String, val headers: Map<String, String> = emptyMap())
data class Playable(val url: String, val subtitles: List<Subtitle>, val headers: Map<String, String>,
                    val alternatives: List<MediaOption> = emptyList())

// Only use explicitly advertised HTTPS alternatives. Never copy the primary request headers.
internal fun Playable.withAlternatives(response: JSONObject): Playable {
    val items = response.optJSONArray("alternatives") ?: return this
    val seen = mutableSetOf(url.toHttpUrlOrNull()?.toString() ?: url)
    val options = mutableListOf<MediaOption>()
    for (i in 0 until minOf(32, items.length())) {
        val entry = items.opt(i)
        val raw = when (entry) {
            is String -> entry
            is JSONObject -> entry.optString("url")
            else -> continue
        }
        val link = raw.toHttpUrlOrNull() ?: continue
        if (link.isHttps && link.username.isEmpty() && link.password.isEmpty() && seen.add(link.toString()))
            options.add(MediaOption(link.toString()))
        if (options.size == 5) break
    }
    return copy(alternatives = options)
}

/**
 * Asks the player service behind braflix for a title's stream directly, by TMDB id, so no web page
 * (and none of its ads) ever loads. Returns an HLS master playlist with every quality.
 */
object Source {
    /** Sources Movio's helper can hand over as a clean stream (no web page, no ads), like the web app. */
    val HELPED = setOf("Club", "Mist", "Main", "Amber", "Nova", "Goo")

    /**
     * Streams found ahead of time (a title's page is open, or you're on its Continue watching card), so pressing
     * Play starts at once. Kept for 10 minutes.
     */
    private val warm = java.util.concurrent.ConcurrentHashMap<String, Pair<Playable, Long>>()
    private val warming = java.util.Collections.synchronizedSet(HashSet<String>())
    private val bg = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    fun warmUp(name: String, kind: Kind, id: Int, season: Int, episode: Int) {
        val k = "$name:$kind:$id:$season:$episode"
        if (warm[k]?.let { System.currentTimeMillis() - it.second < 8 * 60_000 } == true || !warming.add(k)) return
        bg.launch { try { viaHelper(name, kind, id, season, episode)?.let { warm[k] = it to System.currentTimeMillis() } } finally { warming.remove(k) } }
    }
    fun takeWarm(name: String, kind: Kind, id: Int, season: Int, episode: Int): Playable? =
        warm.remove("$name:$kind:$id:$season:$episode")?.takeIf { System.currentTimeMillis() - it.second < 10 * 60_000 }?.first

    /** The helper's stream for [name], or null if that source doesn't have this title. */
    suspend fun viaHelper(name: String, kind: Kind, id: Int, season: Int, episode: Int): Playable? = withContext(Dispatchers.IO) {
        val path = if (kind == Kind.TV) "tv/$id/$season/$episode" else "movie/$id"
        val c = URL("$HELPER/${name.lowercase()}/$path").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000; c.readTimeout = 15_000
            if (c.responseCode !in 200..299) return@withContext null
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            // Goo: Wootly locks its file to whoever asks for it, so the app asks itself.
            o.optString("wootly").takeIf { o.optBoolean("ok") && it.isNotEmpty() }?.let { v ->
                return@withContext wootly(v)?.let { Playable(it, emptyList(), mapOf("Referer" to "https://web.wootly.ch/", "User-Agent" to UA)) }
            }
            val url = o.optString("url")
            if (!o.optBoolean("ok") || !url.startsWith("http")) return@withContext null
            val t = o.optJSONArray("tracks")
            val subs = (0 until (t?.length() ?: 0)).mapNotNull { i ->
                val x = t!!.getJSONObject(i); val f = x.optString("file"); val l = x.optString("label", "Subtitles")
                if (!f.startsWith("http")) null else Subtitle("$l · $name", if (Regex("eng|english", RegexOption.IGNORE_CASE).containsMatchIn(l)) "en" else "und", f)
            }
            // A link the app fetches itself, with the site's own referrer (for hosts that refuse the helper).
            val src = o.optString("src"); val ref = o.optString("ref")
            val primary = if (src.startsWith("http") && ref.startsWith("http")) Playable(src, subs, mapOf("Referer" to ref, "Origin" to ref.trimEnd('/'), "User-Agent" to UA))
            else Playable(url, subs, emptyMap())
            primary.withAlternatives(o)
        } catch (_: Exception) { null } finally { c.disconnect() }
    }

    /** Wootly's file link: open its page, send its play form, wait a moment, then follow its source link. A few tries: it often says no. */
    private fun wootly(v: String): String? {
        val jar = mutableMapOf<String, String>()
        fun req(u: String, ref: String, body: String? = null, range: Boolean = false): Pair<HttpURLConnection, String> {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false; c.connectTimeout = 10_000; c.readTimeout = 15_000
            c.setRequestProperty("User-Agent", UA); c.setRequestProperty("Referer", ref)
            if (jar.isNotEmpty()) c.setRequestProperty("Cookie", jar.entries.joinToString("; ") { "${it.key}=${it.value}" })
            if (range) c.setRequestProperty("Range", "bytes=0-1")
            if (body != null) { c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded"); c.outputStream.use { it.write(body.toByteArray()) } }
            c.headerFields["Set-Cookie"]?.forEach { k -> k.substringBefore(';').split('=', limit = 2).takeIf { it.size == 2 }?.let { jar[it[0]] = it[1] } }
            val text = if (range || c.responseCode >= 300) "" else runCatching { c.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
            return c to text
        }
        repeat(3) {
            runCatching {
                jar.clear()
                val e = Regex("https://web\\.wootly\\.ch/e/[^\"]+").find(req("https://www.wootly.ch/?v=$v", "https://ww1.goojara.to/").second)?.value ?: return@runCatching
                req(e, "https://www.wootly.ch/")
                val pg = req(e, e, "qdfx=1").second
                val vd = Regex("vd=\"([^\"]+)\"").find(pg)?.groupValues?.get(1) ?: return@runCatching
                val tk = Regex("tk=\"([^\"]+)\"").find(pg)?.groupValues?.get(1) ?: return@runCatching
                val src = req("https://web.wootly.ch/grabm?t=$tk&id=$vd", e).second.trim()
                if (!src.startsWith("https://")) return@runCatching
                Thread.sleep(1500)
                val (c, _) = req(src, e, range = true)
                c.getHeaderField("Location")?.takeIf { it.startsWith("http") }?.let { c.disconnect(); return it }
                c.disconnect()
            }
        }
        return null
    }

    const val BASE = "https://vidsrc.party"
    private const val UA = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    val headers = mapOf("Referer" to "$BASE/", "Origin" to BASE, "User-Agent" to UA)

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 12_000
            c.readTimeout = 40_000
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            c.setRequestProperty("Accept", "application/json")
            if (c.responseCode !in 200..299) throw IOException("Source error ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    suspend fun resolve(kind: Kind, id: Int, season: Int, episode: Int): Playable = withContext(Dispatchers.IO) {
        val path = if (kind == Kind.TV) "api/play/tv/$id/$season/$episode" else "api/play/movie/$id"
        var file: JSONObject? = null
        // The service may still be preparing the stream; ask again for up to ~40s.
        for (attempt in 0 until 8) {
            val o = JSONObject(get("$BASE/$path?async=1&wait=1"))
            file = o.optJSONObject("result")?.optJSONObject("file")
            if (file != null && o.optString("status") == "ready") break
            if (o.optString("status") in setOf("error", "failed", "not_found")) throw IOException(o.optString("message", "Not available"))
            delay(5_000)
        }
        val f = file ?: throw IOException("Stream not ready")
        val stream = f.optString("playlist").ifBlank { f.optString("stream") }.ifBlank { throw IOException("No stream") }
        val subs = try { subsFrom(f) } catch (_: Exception) { emptyList() }
        Playable(if (stream.startsWith("http")) stream else BASE + stream, subs, headers)
    }

    /** The service's subtitle list only (used next to Wyzie for every source). */
    suspend fun subtitles(kind: Kind, id: Int, season: Int, episode: Int): List<Subtitle> = withContext(Dispatchers.IO) {
        val path = if (kind == Kind.TV) "api/play/tv/$id/$season/$episode" else "api/play/movie/$id"
        var file: JSONObject? = null
        for (attempt in 0 until 5) {
            val o = JSONObject(get("$BASE/$path?async=1&wait=1"))
            file = o.optJSONObject("result")?.optJSONObject("file")
            if (file != null && o.optString("status") == "ready") break
            if (o.optString("status") in setOf("error", "failed", "not_found")) return@withContext emptyList()
            delay(4_000)
        }
        file?.let { subsFrom(it) } ?: emptyList()
    }

    /** Up to 5 English versions ("English · Alt", "English · Alt 2"…) and one of each other language. */
    private fun subsFrom(f: JSONObject): List<Subtitle> {
        val a = JSONArray(get(BASE + f.optString("subtitles")))
        val count = HashMap<String, Int>()
        return (0 until a.length()).map { a.getJSONObject(it) }
            .map { Subtitle(it.optString("label"), it.optString("lang"), BASE + it.optString("src")) }
            .filter { it.url.endsWith(".vtt") || it.url.endsWith(".srt") }
            .mapNotNull { s ->
                val n = count.getOrDefault(s.lang, 0)
                if (n >= (if (s.lang == "en" || s.lang == I18n.subLang) 5 else 1)) return@mapNotNull null
                count[s.lang] = n + 1
                val name = java.util.Locale(s.lang).displayLanguage.ifBlank { s.label }
                s.copy(label = "$name · Alt" + if (n == 0) "" else " ${n + 1}")
            }
            .sortedBy { if (it.lang == I18n.subLang) 0 else if (it.lang == "en") 1 else 2 }
            .take(20)
    }
}
