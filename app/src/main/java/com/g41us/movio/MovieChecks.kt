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
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Explicit debug action. No web pages, cookies or account credentials are loaded. */
internal object MovieChecks {
    private val client by lazy { OkHttpClient.Builder().followRedirects(false)
        .callTimeout(8, TimeUnit.SECONDS).build() }
    internal data class Result(val label: String, val mime: String? = null)
    internal fun check(url: String): Result = try {
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) return@use Result("HTTP " + response.code)
            val bytes = response.peekBody(512).bytes()
            classify(bytes)
        }
    } catch (e: java.io.IOException) { Result(e.javaClass.simpleName) }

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

    internal fun urls(id: Int) = linkedMapOf(
            "VixSrc" to "https://vixsrc.to/api/movie/$id",
            "VidNest Easy" to "https://new.vidnest.fun/videasy/movie/$id",
            "Vimeus" to "https://vimeus.com/e/movie?tmdb=$id",
            "OneStream" to "https://1embed.cc/embed/movie/$id",
            "VidRock RU" to "https://vidrock.ru/api/movie/$id"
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
                val result = withContext(Dispatchers.IO) { check(url) }
                button.text = "$name · " + result.label
                val mime = result.mime ?: return@launch
                button.isEnabled = true
                button.setOnClickListener {
                    test?.release()
                    val player = ExoPlayer.Builder(activity).build()
                    test = player
                    preview.player = player
                    player.volume = 0f
                    button.text = "$name · Starting…"
                    player.addListener(object : Player.Listener {
                        override fun onRenderedFirstFrame() {
                            if (test === player) button.text = "$name · First frame rendered"
                        }
                        override fun onPlayerError(error: PlaybackException) {
                            if (test === player) button.text = "$name · " + error.errorCodeName
                        }
                    })
                    player.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(mime).build())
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
