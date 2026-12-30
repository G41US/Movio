package com.g41us.movio

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

internal object PlaybackSettings {
    // Health is process-local and only accessed on the player thread.
    val health = HealthWindow()
    private val client by lazy { OkHttpClient.Builder().followRedirects(false).callTimeout(4, TimeUnit.SECONDS).build() }
    private val ref = if (BuildConfig.DEBUG) "feature/player-reliability" else "main"
    private fun prefs(context: Context) = context.getSharedPreferences("source_plan_" + ref.replace('/', '_'), Context.MODE_PRIVATE)
    private fun parse(text: String) = SourcePlan.parse(text, Sources.all.map { it.name }.toSet())
    fun cached(context: Context): SourcePlan {
        val p = prefs(context)
        val age = System.currentTimeMillis() - p.getLong("updated", 0)
        return if (age in 0..86_400_000L) parse(p.getString("text", "").orEmpty()) else SourcePlan()
    }

    suspend fun refresh(context: Context): SourcePlan = withContext(Dispatchers.IO) {
        val p = prefs(context)
        val now = System.currentTimeMillis()
        if (now - p.getLong("checked", 0) !in 0 until 900_000L) {
            p.edit().putLong("checked", now).apply()
            try {
                val url = "https://raw.githubusercontent.com/G41US/Movio/$ref/config/playback-order.txt"
                client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                    if (response.isSuccessful) {
                        val bytes = response.peekBody(4097L).bytes()
                        val text = bytes.toString(Charsets.UTF_8)
                        if (bytes.size <= 4096 && text.lineSequence().firstOrNull() == "# Movio playback v1")
                            p.edit().putLong("updated", now).putString("text", text).apply()
                    }
                }
            } catch (_: java.io.IOException) { /* Cached policy expires after 24 hours. */ }
        }
        cached(context)
    }
}
