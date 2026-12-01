package com.g41us.movio

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Hands the player each file as the source's own page fetched it (see sniff.js "movio-fetch"). */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PageDataSource(
    private val origin: String,
    private val streamHost: String?,
    private val fetch: (url: String, origin: String, done: (Int, ByteArray?) -> Unit) -> Unit,
,
    /** Files from other servers (subtitles and such) load the usual way. */
    private val other: androidx.media3.datasource.DataSource,
) : BaseDataSource(true) {
    private var delegated = false
    private var uri: Uri? = null
    private var body = ByteArray(0)
    private var at = 0
    private var end = 0
    private var started = false

    override fun open(dataSpec: DataSpec): Long {
        if (dataSpec.uri.host != streamHost) { delegated = true; return other.open(dataSpec) }
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val done = CountDownLatch(1)
        var code = 0
        var bytes: ByteArray? = null
        fetch(dataSpec.uri.toString(), origin) { c, b -> code = c; bytes = b; done.countDown() }
        if (!done.await(30, TimeUnit.SECONDS)) throw HttpDataSource.HttpDataSourceException(
            "page didn't answer", dataSpec, androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
        val b = bytes
        if (code !in 200..299 || b == null) throw HttpDataSource.InvalidResponseCodeException(
            code, "page fetch", null, emptyMap(), dataSpec, ByteArray(0))
        body = b
        at = dataSpec.position.toInt().coerceIn(0, b.size)
        end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) b.size else (at + dataSpec.length.toInt()).coerceAtMost(b.size)
        transferStarted(dataSpec)
        started = true
        return (end - at).toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (delegated) return other.read(buffer, offset, length)
        if (length == 0) return 0
        if (at >= end) return C.RESULT_END_OF_INPUT
        val n = minOf(length, end - at)
        System.arraycopy(body, at, buffer, offset, n)
        at += n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = if (delegated) other.uri else uri

    override fun close() {
        if (delegated) { delegated = false; other.close(); return }
        if (started) transferEnded()
        started = false
        uri = null
        body = ByteArray(0)
    }
}
