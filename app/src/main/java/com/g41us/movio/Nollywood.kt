package com.g41us.movio

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File

internal data class YoutubeFilm(
    val id: String, val title: String, val channel: String, val group: String,
    val date: String, val poster: String, val overview: String, val cast: String,
    val tmdbId: Int, val release: String, val rating: String
) {
    val thumbnail get() = "https://i.ytimg.com/vi/$id/hqdefault.jpg"
    val year get() = release.ifBlank { date }.take(4)
    fun matches(query: String, filter: String): Boolean {
        val n = year.toIntOrNull() ?: 0
        val match = when (filter) {
            "" -> true
            "Older" -> n in 1..1989
            "1990s", "2000s", "2010s" -> year.take(3) == filter.take(3)
            else -> year == filter
        }
        return match && listOf(title, channel, group, cast, "Nollywood", "YouTube").any { it.contains(query.trim(), true) }
    }
}

internal object NigerianMovies {
    private const val URL = "https://raw.githubusercontent.com/G41US/Movio/nollywood-data/films.json"
    private val client by lazy { OkHttpClient.Builder().callTimeout(12, java.util.concurrent.TimeUnit.SECONDS).build() }
    private fun parse(raw: String): List<YoutubeFilm> {
        val a = JSONArray(raw)
        return (0 until a.length()).map { i ->
            val v = a.getJSONObject(i)
            YoutubeFilm(v.getString("id"), v.getString("title"), v.getString("channel"),
                v.optString("group"), v.optString("date"), v.optString("poster"),
                v.optString("overview"), v.optString("cast"), v.optInt("tmdbId"),
                v.optString("release"), v.optString("rating"))
        }.filter { it.id.matches(Regex("[A-Za-z0-9_-]{11}")) && it.title.isNotBlank() }
            .distinctBy { it.id }.also { require(it.isNotEmpty()) }
    }

    suspend fun local(context: Context) = withContext(Dispatchers.IO) {
        val cache = File(context.filesDir, "nollywood.json")
        runCatching {
            require(System.currentTimeMillis() - cache.lastModified() < 29L * 86400000)
            parse(cache.readText())
        }.getOrElse { parse(context.assets.open("nollywood-seed.json").bufferedReader().use { it.readText() }) }
    }

    suspend fun refresh(context: Context): List<YoutubeFilm>? = withContext(Dispatchers.IO) {
        val cache = File(context.filesDir, "nollywood.json")
        if (System.currentTimeMillis() - cache.lastModified() in 0L until 1800000L) return@withContext null
        runCatching {
            client.newCall(Request.Builder().url(URL).build()).execute().use { response ->
                require(response.isSuccessful)
                val raw = requireNotNull(response.body).string()
                val films = parse(raw)
                val tmp = File.createTempFile("films", ".tmp", context.filesDir)
                try { tmp.writeText(raw); check(tmp.renameTo(cache)) } finally { tmp.delete() }
                films
            }
        }.getOrNull()
    }
}
