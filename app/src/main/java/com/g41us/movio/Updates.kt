package com.g41us.movio

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(val versionName: String, val apkUrl: String)

/**
 * Updates come from the latest GitHub release of G41US/Movio, published by the Release workflow
 * when version.properties changes. Android only installs them over this app when they're signed
 * with the same key.
 */
object Updates {
    private const val API = "https://api.github.com/repos/G41US/Movio/releases/latest"
    private const val DOWNLOADS = "https://github.com/G41US/Movio/releases/download/"

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 30_000
        instanceFollowRedirects = true
        setRequestProperty("Accept", "application/vnd.github+json")
        setRequestProperty("User-Agent", "Movio-Android/${BuildConfig.VERSION_NAME}")
    }

    /** Blocking. Returns the newest release, or null when this build is already the latest. */
    fun latest(): UpdateInfo? {
        // Movio's helper first: it asks GitHub for everyone, so shared mobile networks don't hit GitHub's limit.
        runCatching {
            val c = URL("$HELPER/version").openConnection() as HttpURLConnection
            c.connectTimeout = 8_000; c.readTimeout = 10_000
            try {
                if (c.responseCode == 200) {
                    val a = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optJSONObject("android")
                    val v = a?.optString("version").orEmpty(); val u = a?.optString("url").orEmpty()
                    if (v.isNotEmpty() && u.startsWith(DOWNLOADS)) return if (isNewer(v, BuildConfig.VERSION_NAME)) UpdateInfo(v, u) else null
                }
            } finally { c.disconnect() }
        }
        return fromGitHub()
    }

    private fun fromGitHub(): UpdateInfo? {
        val conn = open(API)
        try {
            val code = conn.responseCode
            if (code == 404) throw IOException("No release is published yet.")
            if (code !in 200..299) throw IOException("Couldn't reach the update server. Try again later.")
            val release = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val tag = release.optString("tag_name").removePrefix("v")
            val assets = release.optJSONArray("assets")
            val apkUrl = (0 until (assets?.length() ?: 0))
                .map { assets!!.getJSONObject(it) }
                .firstOrNull { it.optString("name").endsWith(".apk", true) }
                ?.optString("browser_download_url")
                ?.takeIf { it.startsWith(DOWNLOADS) }
                ?: throw IOException("The latest release has no app file yet. Try again in a few minutes.")
            return if (isNewer(tag, BuildConfig.VERSION_NAME)) UpdateInfo(tag, apkUrl) else null
        } finally { conn.disconnect() }
    }

    private fun isNewer(latest: String, current: String): Boolean {
        val a = latest.split(".").map { it.toIntOrNull() ?: 0 }
        val b = current.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    fun installedName(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"

    private fun installedCode(context: Context): Long =
        PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))

    private fun validUpdate(context: Context, file: File, version: String): Boolean {
        val archive = context.packageManager.getPackageArchiveInfo(file.path, 0) ?: return false
        return archive.packageName == context.packageName &&
            archive.versionName == version &&
            PackageInfoCompat.getLongVersionCode(archive) > installedCode(context)
    }

    /** Resumable download; preserves a partial APK and reuses a verified cached APK. */
    fun download(context: Context, info: UpdateInfo, onProgress: (UpdateProgress) -> Unit): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val apk = File(dir, "Movio.apk")
        if (apk.exists()) {
            if (validUpdate(context, apk, info.versionName)) {
                onProgress(UpdateProgress(100, 0L, 0L))
                return apk
            }
            apk.delete()
        }

        val part = File(dir, "Movio.apk.part")
        val urlFile = File(dir, "Movio.apk.url")
        if (!part.exists() || !urlFile.exists() || urlFile.readText() != info.apkUrl) {
            part.delete()
            urlFile.writeText(info.apkUrl)
        }

        var offset = part.length()
        val conn = open(info.apkUrl)
        try {
            if (offset > 0) conn.setRequestProperty("Range", "bytes=$offset-")
            var code = conn.responseCode
            if (offset > 0 && code == HttpURLConnection.HTTP_OK) {
                part.delete()
                offset = 0L
            } else if (code != HttpURLConnection.HTTP_PARTIAL && code !in 200..299) {
                throw IOException("Download failed (HTTP $code). Try again.")
            }

            val rangeTotal = conn.getHeaderField("Content-Range")
                ?.substringAfterLast("/")
                ?.toLongOrNull()
                ?.takeIf { it > 0 }
            val total = rangeTotal ?: conn.contentLengthLong.let { length ->
                if (length > 0 && offset > 0 && code == HttpURLConnection.HTTP_PARTIAL) offset + length else length
            }
            var done = offset
            var lastBytes = done
            var lastTime = android.os.SystemClock.elapsedRealtime()
            val startedAt = lastTime
            val startedBytes = done
            var shownPct = -2
            var shownTime = lastTime
            onProgress(UpdateProgress(if (total > 0) (done * 100 / total).toInt() else -1, 0L, -1L))
            conn.inputStream.buffered().use { input ->
                java.io.FileOutputStream(part, offset > 0L && code == HttpURLConnection.HTTP_PARTIAL).buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        val now = android.os.SystemClock.elapsedRealtime()
                        val elapsed = (now - lastTime).coerceAtLeast(1L)
                        val speed = ((done - lastBytes) * 1000L / elapsed).coerceAtLeast(0L)
                        val pct = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else -1
                        if (pct != shownPct || now - shownTime >= 500L) {
                            val average = if (now > startedAt) ((done - startedBytes) * 1000L / (now - startedAt)).coerceAtLeast(0L) else speed
                            val remaining = if (total > done && speed > 0) (total - done) / speed else -1L
                            onProgress(UpdateProgress(pct, speed, remaining))
                            shownPct = pct
                            shownTime = now
                            lastBytes = done
                            lastTime = now
                        }
                    }
                }
            }
            if (total > 0 && part.length() != total) {
                throw IOException("Download incomplete (${part.length()} of $total bytes). Retry to resume.")
            }
            if (!part.renameTo(apk)) throw IOException("Couldn't save the update.")
            if (!validUpdate(context, apk, info.versionName)) {
                apk.delete()
                throw IOException("The downloaded file wasn't a valid newer Movio update.")
            }
            onProgress(UpdateProgress(100, 0L, 0L))
            return apk
        } finally {
            conn.disconnect()
        }
    }

    data class UpdateProgress(val pct: Int, val bytesPerSecond: Long, val secondsRemaining: Long)

    /** Returns false when the user first has to allow Movio to install apps. */
    fun install(context: Context, apk: File): Boolean {
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                return false
            } catch (_: ActivityNotFoundException) { }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return true
    }
}
