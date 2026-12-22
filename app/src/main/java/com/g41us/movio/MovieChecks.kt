package com.g41us.movio

import android.app.AlertDialog
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Explicit debug action. No web pages, cookies or account credentials are loaded. */
internal object MovieChecks {
    private val client by lazy { OkHttpClient.Builder().followRedirects(false)
        .callTimeout(14, TimeUnit.SECONDS).build() }
    internal data class Result(val label: String, val mime: String? = null,
        val tracks: List<MovieResponses.Track> = emptyList(),
        val external: List<MovieResponses.Track> = emptyList())

    internal fun check(name: String, id: Int, url: String, transport: OkHttpClient = client): Result = try {
        transport.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) return@use Result("HTTP " + response.code)
            val kind = classify(response.peekBody(512).bytes())
            if (kind.mime != null) return@use kind.copy(tracks = listOf(MovieResponses.Track("Direct", url, kind.mime)))
            if (!kind.label.startsWith("JSON")) return@use kind
            val bytes = response.peekBody(262145L).bytes()
            if (bytes.size > 262144) return@use Result("JSON too large")
            val parsed = MovieResponses.parse(name, id, bytes.toString(Charsets.UTF_8))
            // No automatic requests to third-party URLs supplied by a response.
            val allowed = parsed.tracks.filter { it.url.toHttpUrlOrNull()?.host == response.request.url.host }
            val skipped = parsed.tracks.size - allowed.size
            Result(parsed.description + if (skipped > 0) " · $skipped external" else "", tracks = allowed, external = parsed.tracks - allowed.toSet())
        }
    } catch (e: java.io.IOException) { Result(e.javaClass.simpleName) }
      catch (_: org.json.JSONException) { Result("Invalid JSON") }

    internal fun classify(bytes: ByteArray): Result {
        val prefix = bytes.toString(Charsets.UTF_8).trimStart()
        return when {
            prefix.startsWith("#EXTM3U") -> Result("Test HLS", MimeTypes.APPLICATION_M3U8)
            bytes.size >= 8 && String(bytes, 4, 4, Charsets.US_ASCII) == "ftyp" -> Result("Test MP4", MimeTypes.VIDEO_MP4)
            prefix.startsWith("<") -> Result("Web page")
            prefix.startsWith("{") || prefix.startsWith("[") -> Result("JSON · needs adapter")
            else -> Result("Unknown format")
        }
    }

    // Landing pages and search responses are diagnostics only. They do not count as video.
    internal fun urls(id: Int) = linkedMapOf(
        "Movy" to "https://www.movy.sx/movie/$id",
        "Cinejoy" to "https://cinejoy.pk/",
        "Atlantic" to "https://it.hls.lol/resolve?tmdbId=$id&type=movie",
        "FPrime" to "https://storage.insidethisplaceiswarm.cc/content/movie/$id",
        "BingeBang" to if (id == 10378) "https://bingebang.st/api/search/movie?query=Big%20Buck%20Bunny" else "https://bingebang.st/"
    )

    fun show(activity: ComponentActivity, id: Int) {
        if (!BuildConfig.DEBUG || id <= 0) return
        val urls = urls(id)
        val layout = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val preview = PlayerView(activity)
        layout.addView(preview, -1, (150 * activity.resources.displayMetrics.density).toInt())
        val dialog = AlertDialog.Builder(activity).setTitle("Native playback check")
            .setView(ScrollView(activity).apply { addView(layout) })
            .setNegativeButton("Close", null).create()
        var test: ExoPlayer? = null
        val jobs = urls.map { (name, url) ->
            val button = Button(activity).apply { text = "$name · Checking…"; isEnabled = false }
            layout.addView(button)
            activity.lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) { check(name, id, url) }
                button.text = "$name · " + result.label
                if (result.tracks.isEmpty()) return@launch
                var index = 0
                button.isEnabled = true
                button.setOnClickListener {
                    val track = result.tracks[index]
                    index = (index + 1) % result.tracks.size
                    val title = "$name · ${track.server}"
                    test?.release()
                    val player = ExoPlayer.Builder(activity).build()
                    test = player
                    preview.player = player
                    player.volume = 0f
                    button.text = "$title · Starting…"
                    player.addListener(object : Player.Listener {
                        override fun onRenderedFirstFrame() {
                            if (test === player) button.text = "$title · First frame rendered"
                        }
                        override fun onPlayerError(error: PlaybackException) {
                            if (test === player) button.text = "$title · " + error.errorCodeName
                        }
                    })
                    player.setMediaItem(MediaItem.Builder().setUri(track.url).setMimeType(track.mime).build())
                    player.prepare()
                    player.play()
                }
            }
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) dialog.dismiss()
        }
        activity.lifecycle.addObserver(observer)
        dialog.setOnDismissListener {
            activity.lifecycle.removeObserver(observer)
            jobs.forEach { it.cancel() }
            preview.player = null
            test?.release()
            test = null
        }
        dialog.show()
    }
}
