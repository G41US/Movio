package com.g41us.movio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** The remote file can only exclude known names from automatic selection. */
internal object SourcePolicyFeed {
    private val client = OkHttpClient.Builder().callTimeout(4, TimeUnit.SECONDS).followRedirects(false).build()
    private var refreshed = -1L
    private var cached = emptySet<String>()
    suspend fun read(): Set<String> {
        val now = android.os.SystemClock.elapsedRealtime()
        if (refreshed >= 0 && now - refreshed < 900_000L) return cached
        refreshed = now
        cached = withContext(Dispatchers.IO) {
            try {
                val url = "https://raw.githubusercontent.com/G41US/Movio/main/config/playback-disabled.txt"
                client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                    if (!response.isSuccessful) return@use emptySet<String>()
                    val lines = response.peekBody(4097).string()
                    if (lines.length > 4096) return@use emptySet<String>()
                    val known = Sources.all.map { it.name }.toSet()
                    lines.lineSequence().map { it.trim() }.filter { it in known }.toSet()
                }
            } catch (_: java.io.IOException) { emptySet<String>() }
        }
        return cached
    }
    fun current() = cached
}
