package com.g41us.movio

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Anonymous check-ins for the admin page: a random id for this device, phone or TV, and the app version,
 * sent when Movio opens and every few minutes while something plays. No names, emails or accounts.
 */
object Ping {
    private val bg = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun deviceId(c: Context): String = id(c)
    private fun id(c: Context): String {
        val p = c.getSharedPreferences("movio_misc", Context.MODE_PRIVATE)
        return p.getString("device_id", null) ?: UUID.randomUUID().toString().also { p.edit().putString("device_id", it).apply() }
    }

    private fun platform(c: Context) =
        if (c.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            c.getSystemService(android.app.UiModeManager::class.java)?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION) "tv" else "phone"

    private fun send(c: Context, extra: JSONObject.() -> Unit = {}) {
        val app = c.applicationContext
        bg.launch {
            runCatching {
                val body = JSONObject().put("d", id(app)).put("p", platform(app)).put("v", BuildConfig.VERSION_NAME).apply(extra).toString()
                val h = URL("$HELPER/ping").openConnection() as HttpURLConnection
                h.requestMethod = "POST"; h.doOutput = true; h.connectTimeout = 8000; h.readTimeout = 8000
                h.setRequestProperty("Content-Type", "application/json")
                h.setRequestProperty("User-Agent", "Movio-Android/${BuildConfig.VERSION_NAME}")
                h.outputStream.use { it.write(body.toByteArray()) }
                h.responseCode; h.disconnect()
            }
        }
    }

    fun open(c: Context) = send(c)
    /** [kind]: "movie", "tv" or "live". */
    fun watching(c: Context, title: String, kind: String) = send(c) { put("w", title); put("k", kind) }
    fun stopped(c: Context) = send(c) { put("stop", true) }

    /** A stream that wouldn't start: which source, the stream's host and the player's error (no personal data). */
    fun problem(c: Context, src: String, title: String, stage: String, url: String?, err: Throwable? = null, ms: Long = 0) {
        val app = c.applicationContext
        bg.launch {
            runCatching {
                var http: Int? = null; var e: Throwable? = err
                var detail = ""
                while (e != null) {
                    if (e is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                        http = e.responseCode
                        detail = " | url=" + e.dataSpec.uri.toString().take(140) + " | sent=" + e.dataSpec.httpRequestHeaders.keys.joinToString(",") +
                            " | server=" + e.headerFields.entries.filter { it.key != null }.joinToString(";") { "${it.key}:${it.value.firstOrNull()?.take(40)}" }.take(300)
                    }
                    e = e.cause
                }
                val code = (err as? androidx.media3.common.PlaybackException)?.errorCodeName
                val msg = generateSequence(err) { it.cause }.take(4).joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message ?: ""}" }
                val body = JSONObject().put("p", platform(app)).put("v", BuildConfig.VERSION_NAME).put("src", src).put("title", title).put("stage", stage)
                    .put("host", url?.let { runCatching { java.net.URI(it).host }.getOrNull() } ?: "").put("err", (msg + detail).take(900)).put("code", code ?: "").put("ms", ms)
                    .apply { if (http != null) put("http", http) }.toString()
                val h = URL("$HELPER/diag").openConnection() as HttpURLConnection
                h.requestMethod = "POST"; h.doOutput = true; h.connectTimeout = 8000; h.readTimeout = 8000
                h.setRequestProperty("Content-Type", "application/json")
                h.outputStream.use { it.write(body.toByteArray()) }
                h.responseCode; h.disconnect()
            }
        }
    }
}
