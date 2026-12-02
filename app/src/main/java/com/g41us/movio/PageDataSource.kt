package com.g41us.movio

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.InputStream
import java.net.HttpURLConnection

/**
 * For servers that answer each link once: files come from what the hidden page loaded through Movio ([relayed]),
 * waiting a while for ones the page hasn't reached yet; only if it never does, Movio asks for it itself ([open]).
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PageDataSource(
    private val relayed: (String) -> ByteArray?,
    private val open: (String) -> HttpURLConnection,
    private val answered: (HttpURLConnection) -> Unit,
) : BaseDataSource(true) {
    private var uri: Uri? = null
    private var input: InputStream? = null
    private var conn: HttpURLConnection? = null
    private var left = C.LENGTH_UNSET.toLong()
    private var started = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val u = dataSpec.uri.toString()
        val stream: InputStream
        var size: Long
        var cached = relayed(u)
        val until = System.currentTimeMillis() + 25_000
        while (cached == null && System.currentTimeMillis() < until) { Thread.sleep(200); cached = relayed(u) }
        if (cached != null) {
            stream = cached.inputStream()
            size = cached.size.toLong()
        } else {
            val c = open(u)
            if (dataSpec.position > 0) c.setRequestProperty("Range", "bytes=${dataSpec.position}-")
            conn = c
            val code = c.responseCode
            answered(c)
            if (code !in 200..299) throw HttpDataSource.InvalidResponseCodeException(code, c.responseMessage, null, c.headerFields, dataSpec, ByteArray(0))
            stream = c.inputStream
            size = c.contentLengthLong
            // The server ignored the range: skip to the asked-for spot ourselves.
            if (dataSpec.position > 0 && code == 200) { stream.skipFully(dataSpec.position); if (size > 0) size -= dataSpec.position }
            input = stream
            left = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else size.takeIf { it >= 0 } ?: C.LENGTH_UNSET.toLong()
            transferStarted(dataSpec); started = true
            return left
        }
        stream.skipFully(dataSpec.position)
        input = stream
        left = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else size - dataSpec.position
        transferStarted(dataSpec); started = true
        return left
    }

    private fun InputStream.skipFully(n: Long) { var r = n; while (r > 0) { val k = skip(r); if (k <= 0) { if (read() < 0) return; r-- } else r -= k } }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val want = if (left == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), left).toInt()
        val n = input!!.read(buffer, offset, want)
        if (n < 0) return C.RESULT_END_OF_INPUT
        if (left != C.LENGTH_UNSET.toLong()) left -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        runCatching { input?.close() }
        conn?.disconnect()
        input = null; conn = null; uri = null
        if (started) { started = false; transferEnded() }
    }
}
