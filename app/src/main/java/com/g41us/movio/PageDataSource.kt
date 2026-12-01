package com.g41us.movio

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec

/** Playlists Movio caught in the page's place come from [caught]; everything else loads through [other]. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PageDataSource(private val caught: Map<String, ByteArray>, private val other: DataSource) : BaseDataSource(true) {
    private var uri: Uri? = null
    private var body: ByteArray? = null
    private var at = 0
    private var end = 0

    override fun open(dataSpec: DataSpec): Long {
        val b = caught[dataSpec.uri.toString()] ?: run { body = null; return other.open(dataSpec) }
        body = b
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        at = dataSpec.position.toInt().coerceIn(0, b.size)
        end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) b.size else (at + dataSpec.length.toInt()).coerceAtMost(b.size)
        transferStarted(dataSpec)
        return (end - at).toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val b = body ?: return other.read(buffer, offset, length)
        if (length == 0) return 0
        if (at >= end) return C.RESULT_END_OF_INPUT
        val n = minOf(length, end - at)
        System.arraycopy(b, at, buffer, offset, n)
        at += n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = if (body != null) uri else other.uri

    override fun close() {
        if (body != null) { body = null; transferEnded() } else other.close()
    }
}
