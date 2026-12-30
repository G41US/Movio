package com.g41us.movio

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** Caller owns the candidate and releases it on cancellation, failure or supersession. */
internal suspend fun ExoPlayer.prepareReplacement(media: MediaSource, position: Long, expected: Long, timeout: Long = 15_000): Boolean {
    val ready = CompletableDeferred<Boolean>()
    val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                ready.complete(currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO) && matchesRuntime(duration, expected))
            } else if (playbackState == Player.STATE_ENDED) ready.complete(false)
        }
        override fun onPlayerError(error: PlaybackException) { ready.complete(false) }
    }
    addListener(listener)
    try {
        playWhenReady = false
        setMediaSource(media, position.coerceAtLeast(0))
        prepare()
        return withTimeoutOrNull(timeout) { ready.await() } == true
    } finally {
        removeListener(listener)
    }
}

internal fun ExoPlayer.syncReplacement(previous: ExoPlayer) {
    playbackParameters = previous.playbackParameters
    volume = previous.volume
    val target = previous.currentPosition.coerceAtLeast(0)
    if (kotlin.math.abs(currentPosition - target) > 250L) seekTo(target)
    playWhenReady = previous.playWhenReady
}
