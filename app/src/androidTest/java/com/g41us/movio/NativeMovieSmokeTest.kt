package com.g41us.movio

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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

    private fun isPublicRange(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val a = bytes[0].toInt() and 255
        val b = bytes[1].toInt() and 255
        return a in 1..223 && !(a == 100 && b in 64..127) && !(a == 198 && b in 18..19)
    }

    // Isolated instrumentation client for the CC test movie only. No credentials or cookies.
    private val publicClient = okhttp3.OkHttpClient.Builder()
        .callTimeout(18, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .dns(object : okhttp3.Dns {
            override fun lookup(hostname: String): List<java.net.InetAddress> {
                val ipv4 = okhttp3.Dns.SYSTEM.lookup(hostname).filter { it is java.net.Inet4Address &&
                    !it.isAnyLocalAddress && !it.isSiteLocalAddress && !it.isLinkLocalAddress &&
                    !it.isLoopbackAddress && !it.isMulticastAddress &&
                    isPublicRange(it.address) }
                if (ipv4.isEmpty()) throw java.net.UnknownHostException()
                return ipv4
            }
        })
        .addNetworkInterceptor { chain ->
            val url = chain.request().url
            if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty())
                throw java.io.IOException("Unsupported destination")
            val stage = when (url.encodedPath.substringAfterLast('.').lowercase()) {
                "m3u8" -> "playlist"
                "m4s", "ts", "aac", "mp4" -> "media"
                else -> "request"
            }
            val response = chain.proceed(chain.request())
            Log.i("MovieTransport", "$stage ${url.host} HTTP ${response.code}")
            response
        }
        .addInterceptor { chain ->
            val response = chain.proceed(chain.request())
            val host = response.request.url.host
            if (response.isSuccessful && response.header("Content-Type").orEmpty().contains("json", true)) {
                // Only emit a fixed vocabulary of field names, never values or signed URLs.
                val sample = runCatching { response.peekBody(4096).string() }.getOrDefault("")
                val fields = listOf("success", "error", "message", "data", "sources", "streams", "url",
                    "playlist", "file", "embed", "src", "servers", "results", "found", "status", "providers")
                    .filter { sample.contains("\"" + it + "\"") }
                Log.i("MovieTransport", "$host JSON fields $fields")
            }
            response
        }
        .eventListener(object : okhttp3.EventListener() {
            override fun callFailed(call: okhttp3.Call, ioe: java.io.IOException) {
                Log.i("MovieTransport", "${call.request().url.host} ${ioe.javaClass.simpleName}")
            }
        }).build()

    // Read public availability flags. Never forward credentials, host overrides or custom headers.
    private fun catalog(): Map<String, org.json.JSONObject> {
        val request = okhttp3.Request.Builder().url("https://cdn.voltra.tv/new/newconfig.json").build()
        return publicClient.newCall(request).execute().use { response ->
            check(response.isSuccessful)
            val movies = org.json.JSONObject(response.peekBody(524288L).string())
                .getJSONObject("config").getJSONObject("servers").getJSONArray("movies")
            (0 until movies.length()).associate { i ->
                val row = movies.getJSONObject(i)
                row.getString("id") to row
            }
        }
    }

    private fun targets(id: Int): Map<String, String> {
        val config = runCatching { catalog() }.getOrElse {
            Log.i("MovieSmoke", "Configuration unavailable: " + it.javaClass.simpleName)
            emptyMap()
        }
        val names = listOf("Movy", "Cinejoy", "Atlantic", "FPrime", "PelisPedia", "VixSrc", "BingeBang",
            "Chillflix", "Lightflix", "Dulo", "Nexa", "Rive", "FlyStream", "Zenox", "Koddo", "CineLite", "Vimeus", "LaMovie")
        fun enabled(name: String) = config[name.lowercase()]?.let { it.optBoolean("enabled") && !it.optBoolean("premium") } == true
        if (config.isNotEmpty()) {
            Log.i("MovieSmoke", "Enabled: " + names.filter { enabled(it) })
            Log.i("MovieSmoke", "Disabled or restricted: " + names.filter { it.lowercase() in config && !enabled(it) })
            Log.i("MovieSmoke", "Absent: " + names.filter { it.lowercase() !in config })
        }
        if (config.isEmpty()) return emptyMap()
        for (name in names.filter { enabled(it) }) {
            val row = config.getValue(name.lowercase())
            val hosts = listOf("origin","api_url","movie_url","storage_url","runtime_url","search_url","player_url","referer")
                .mapNotNull { key -> row.optString(key).toHttpUrlOrNull()?.host }.distinct()
            Log.i("MovieSmoke", "Config $name $hosts")
        }
        val checks = MovieChecks.urls(id)
        checks["VixSrc"] = "https://vixsrc.to/api/movie/$id"
        checks["Lightflix"] = "https://velarium.cc/en/watch/movie/$id"
        checks["Nexa"] = "https://providers.nexa.mov/v1/runtime.json"
        checks["PelisPedia"] = "https://pelispedia.mov/"
        val hosts = mapOf("Dulo" to "zcdn2.2wwlgkfo-31a.workers.dev", "Chillflix" to "www.chillflix.pw",
            "Rive" to "scrapper.rivestream.app")
        for ((name, host) in hosts) {
            val row = config[name.lowercase()]
            val raw = row?.optString("api_url").orEmpty()
            val base = raw.substringBefore('?').trimEnd('/')
            val suffix = when (name) {
                "Dulo" -> "?tmdb=$id&type=movie"
                "Chillflix" -> "?type=movie&tmdbId=$id"
                else -> "?provider=primevids&id=$id&type=movie"
            }
            if (base.startsWith("https://$host/") && '{' !in base && '#' !in base && '%' !in base) {
                checks[name] = base + suffix
            } else {
                checks[name] = "https://$host/"
                Log.i("MovieSmoke", "$name: homepage only")
            }
        }
        return checks.filterKeys { enabled(it) }
    }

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
                    val causes = generateSequence<Throwable>(error) { it.cause }.take(6)
                        .joinToString("/") { cause ->
                            if (cause is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)
                                "HTTP " + cause.responseCode else cause.javaClass.simpleName
                        }
                    result = error.errorCodeName + " " + causes
                    done.countDown()
                }
            })
            player.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(mime).build())
            player.prepare()
            player.play()
        }
        try {
            done.await(38, TimeUnit.SECONDS)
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
            "VixSrc" to """{"url":"$testUrl"}""",
            "Dulo" to """{"data":{"url":"$testUrl"}}""",
            "Rive" to """{"data":{"sources":[{"file":"$testUrl"}]}}""",
            "Chillflix" to """{"streams":[{"url":"$testUrl"}]}""",
            "BingeBang" to """{"servers":[{"label":"Main","url":"$testUrl"}]}"""
        )
        for ((name, sample) in fixtures) {
            assertEquals(name, 1, MovieResponses.parse(name, 10378, sample).tracks.size)
        }
        assertEquals(0, MovieResponses.parse("FPrime", 9, fixtures.getValue("FPrime")).tracks.size)
        assertEquals(0, MovieResponses.parse("Atlantic", 10378, """{"sources":[{"url":"http://example.org/file.mp4"}]}""").tracks.size)
        assertEquals("JSON src · embed URL", MovieResponses.parse("VixSrc", 10378,
            """{"src":"https://example.org/embed/10378"}""").description)
        assertEquals(1, MovieResponses.parse("VixSrc", 10378, """{"src":"$testUrl"}""").tracks.size)
        assertEquals(1, MovieResponses.parse("Rive", 10378, """{"data":"$testUrl"}""").tracks.size)
        assertEquals(0, MovieResponses.parse("Rive", 10378, """{"data":"opaque"}""").tracks.size)
        file.delete()
        if (InstrumentationRegistry.getArguments().getString("live") == "yes") {
            val hls = render("https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_4x3/bipbop_4x3_variant.m3u8", MimeTypes.APPLICATION_M3U8)
            Log.i("MovieSmoke", "Network HLS control = $hls")
            // Independent public catalogue checks. Do not send a movie ID or promote a redirect to a provider.
            for (host in listOf("movy.ro", "movytv.cc")) {
                val result = runCatching {
                    val request = okhttp3.Request.Builder().url("https://$host/").build()
                    publicClient.newCall(request).execute().use { response ->
                        val html = response.peekBody(262144).string()
                        val links = listOf("movytv.cc", "movy.sx", "movy.ro")
                            .filter { html.contains("https://$it/") || html.contains("https://www.$it/") }
                        val catalogue = html.contains("/movie/") || html.contains("/movies/")
                        "HTTP ${response.code} final=${response.request.url.host} links=$links catalogueLinks=$catalogue"
                    }
                }.getOrElse { it.javaClass.simpleName }
                Log.i("MovieSmoke", "Site only $host $result")
            }
            val targets = targets(10378)
            check(targets.isNotEmpty()) { "No configured providers tested" }
            for ((name, url) in targets) {
                val report = runCatching {
                    val probe = MovieChecks.check(name, 10378, url, publicClient)
                    var result = probe.label
                    if (name in setOf("Nexa", "Cinejoy", "PelisPedia", "Lightflix", "Movy", "BingeBang") || url.endsWith("/")) {
                        return@runCatching "Discovery only · " + result
                    }
                    for ((i, track) in (probe.tracks + probe.external).take(3).withIndex()) {
                        Log.i("MovieSmoke", "$name candidate host " + track.url.toHttpUrlOrNull()?.host)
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
