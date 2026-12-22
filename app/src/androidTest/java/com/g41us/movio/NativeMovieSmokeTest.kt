package com.g41us.movio

import android.graphics.SurfaceTexture
import android.util.Log
import android.view.Surface
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Run explicitly with a Creative Commons film. Availability is observational. */
class NativeMovieSmokeTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    // Isolated instrumentation client for the CC test movie only. No credentials or cookies.
    private val publicClient = okhttp3.OkHttpClient.Builder()
        .callTimeout(18, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .dns(object : okhttp3.Dns {
            override fun lookup(hostname: String): List<java.net.InetAddress> {
                val ipv4 = okhttp3.Dns.SYSTEM.lookup(hostname).filter { it is java.net.Inet4Address &&
                    !it.isAnyLocalAddress && !it.isSiteLocalAddress && !it.isLinkLocalAddress &&
                    !it.isLoopbackAddress && !it.isMulticastAddress &&
                    !it.hostAddress.orEmpty().matches(Regex("^(100\\\\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])|198\\\\.1[89]|0)\\\\..*")) }
                if (ipv4.isEmpty()) throw java.net.UnknownHostException()
                return ipv4
            }
        })
        .addNetworkInterceptor { chain ->
            val url = chain.request().url
            if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty())
                throw java.io.IOException("Unsupported destination")
            chain.proceed(chain.request())
        }.build()

    private fun render(url: String, mime: String): String {
        val done = CountDownLatch(1)
        var result = "TIMEOUT"
        lateinit var player: ExoPlayer
        lateinit var texture: SurfaceTexture
        lateinit var surface: Surface
        inst.runOnMainSync {
            texture = SurfaceTexture(0)
            surface = Surface(texture)
            val builder = ExoPlayer.Builder(inst.targetContext)
            if (url.startsWith("https://")) {
                val http = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(publicClient)
                builder.setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(http))
            }
            player = builder.build()
            player.setVideoSurface(surface)
            player.volume = 0f
            player.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    result = "FRAME"
                    done.countDown()
                }
                override fun onPlayerError(error: PlaybackException) {
                    result = error.errorCodeName
                    done.countDown()
                }
            })
            player.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(mime).build())
            player.prepare()
            player.play()
        }
        try {
            done.await(20, TimeUnit.SECONDS)
        } finally {
            inst.runOnMainSync {
                player.release()
                surface.release()
                texture.release()
            }
        }
        return result
    }

    @Test fun observeNativePlayback() {
        val file = File(inst.targetContext.cacheDir, "control.mp4")
        inst.context.assets.open("control.mp4").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        val control = render(android.net.Uri.fromFile(file).toString(), MimeTypes.VIDEO_MP4)
        Log.i("MovieSmoke", "Control = $control")
        val testUrl = "https://media.example.org/sample.mp4"
        val fixtures = mapOf(
            "Movy" to """{"playlist":"https://media.example.org/playlist.m3u8"}""",
            "Cinejoy" to """{"stream":{"qualities":[{"file":"$testUrl"}]}}""",
            "Atlantic" to """{"sources":[{"url":"opaque"},{"type":"hls","url":"https://media.example.org/hls"}]}""",
            "FPrime" to """{"tmdb_id":10378,"media_type":"movie","sources":[{"url":"$testUrl"},{"url":"$testUrl"}]}""",
            "BingeBang" to """{"servers":[{"label":"Main","url":"$testUrl"}]}"""
        )
        for ((name, sample) in fixtures) {
            assertEquals(name, 1, MovieResponses.parse(name, 10378, sample).tracks.size)
        }
        assertEquals(0, MovieResponses.parse("FPrime", 9, fixtures.getValue("FPrime")).tracks.size)
        assertEquals(0, MovieResponses.parse("Atlantic", 10378, """{"sources":[{"url":"http://example.org/file.mp4"}]}""").tracks.size)
        file.delete()
        if (InstrumentationRegistry.getArguments().getString("live") == "yes") {
            for ((name, url) in MovieChecks.urls(10378)) {
                val report = runCatching {
                    val probe = MovieChecks.check(name, 10378, url, publicClient)
                    var result = probe.label
                    for ((i, track) in (probe.tracks + probe.external).take(3).withIndex()) {
                        val status = track.mime.substringAfter("/") + " " + render(track.url, track.mime)
                        result += " · option ${i+1} $status"
                        if (status.endsWith(" FRAME")) break
                    }
                    result
                }.getOrElse { it.javaClass.simpleName }
                Log.i("MovieSmoke", "$name = $report")
            }
        }
        assertEquals("FRAME", control)
    }
}
