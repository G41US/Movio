package com.g41us.movio

import androidx.media3.common.MimeTypes
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Debug diagnostics only. Accept explicit media fields, never scripts, tickets or opaque payloads. */
internal object MovieResponses {
    data class Track(val server: String, val url: String, val mime: String)
    data class Parsed(val description: String, val tracks: List<Track> = emptyList())

    fun parse(name: String, id: Int, body: String): Parsed {
        val root = JSONTokener(body).nextValue()
        val obj = root as? JSONObject
        if (name == "BingeBang") {
            val results = obj?.optJSONArray("results")
            if (results != null) return Parsed("Search results: " + results.length())
        }
        if (obj?.optBoolean("found", true) == false) return Parsed("No match")
        val data = obj?.optJSONObject("data") ?: obj
        for (row in listOfNotNull(obj, data)) {
            for (key in listOf("tmdb_id", "tmdbId")) {
                if (row.has(key) && row.optInt(key, -1) != id) return Parsed("Title mismatch")
            }
            if (row.optString("media_type", "movie") != "movie") return Parsed("Wrong media type")
        }
        val tracks = mutableListOf<Track>()
        fun add(raw: String, type: String, label: String) {
            val url = raw.toHttpUrlOrNull() ?: return
            if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return
            val path = url.encodedPath.lowercase()
            val mime = when {
                path.endsWith(".m3u8") || type.lowercase() in setOf("hls", "m3u8") -> MimeTypes.APPLICATION_M3U8
                path.endsWith(".mp4") || type.lowercase() == "mp4" -> MimeTypes.VIDEO_MP4
                else -> return
            }
            tracks.add(Track(label.take(36), url.toString(), mime))
        }
        fun row(entry: JSONObject, label: String) {
            val url = entry.optString("url").ifBlank { entry.optString("file") }
            if (name == "VixSrc" || name == "Rive") {
                // src may point at an HTML embed. Require an explicit media extension.
                add(entry.optString("src"), "", label)
            }
            add(url, entry.optString("type").ifBlank { entry.optString("format") }, entry.optString("label").ifBlank {
                entry.optString("quality").ifBlank { label }
            })
        }
        fun rows(items: JSONArray?) {
            if (items == null) return
            for (i in 0 until minOf(items.length(), 32)) {
                items.optJSONObject(i)?.let { row(it, "Source " + (i + 1)) }
            }
        }
        when (name) {
            "Movy", "Cinejoy" -> {
                add(data?.optString("playlist").orEmpty(), "hls", "Playlist")
                val stream = data?.optJSONObject("stream") ?: data
                stream?.let { row(it, "Stream") }
                rows(stream?.optJSONArray("qualities"))
                rows(stream?.optJSONArray("sources"))
            }
            "Atlantic", "FPrime", "Dulo", "Chillflix", "Rive", "VixSrc" -> {
                if (name == "Rive") add(obj?.optString("data").orEmpty(), "", "Main")
                data?.let { row(it, "Main") }
                rows(data?.optJSONArray("sources"))
                rows(data?.optJSONArray("streams"))
                rows(obj?.optJSONArray("data"))
                rows(root as? JSONArray)
            }
            "BingeBang" -> rows(data?.optJSONArray("servers"))
        }
        val unique = tracks.distinctBy { it.url }
        if (unique.isEmpty() && (name == "VixSrc" || name == "Rive")) {
            val field = if (name == "VixSrc") "src" else "data"
            val value = obj?.opt(field)
            val kind = when (value) {
                is String -> when {
                    value.isBlank() -> "empty"
                    value.contains("/embed/") -> "embed URL"
                    value.toHttpUrlOrNull() != null -> "non-media URL"
                    value.startsWith("<") -> "markup"
                    else -> "opaque text"
                }
                is JSONArray -> "list of " + value.length()
                is JSONObject -> "object without recognized media"
                else -> "missing or null"
            }
            return Parsed("JSON $field · $kind")
        }
        return Parsed(if (unique.isEmpty()) "JSON without plain media" else "Media options: " + unique.size, unique)
    }
}
