package com.g41us.movio

import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * The film playing inside a source's own page (Server 4, Server 6, VIP: their video servers only answer the site's
 * player), driven by Movio's own controls. [send] passes a command to the page (see sniff.js "movio-cmd").
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PagePlayer(looper: Looper, private val send: (String) -> Unit) : SimpleBasePlayer(looper) {
    private var pos = 0L
    private var dur = C.TIME_UNSET
    private var playing = false
    private var waiting = true
    private var rate = 1f
    private var at = SystemClock.elapsedRealtime()

    /** What the page reports, twice a second. */
    fun update(posMs: Long, durMs: Long, paused: Boolean, stalled: Boolean) {
        pos = posMs; dur = if (durMs > 0) durMs else C.TIME_UNSET
        playing = !paused; waiting = stalled
        at = SystemClock.elapsedRealtime()
        invalidateState()
    }

    private fun now(): Long =
        if (playing && !waiting) pos + ((SystemClock.elapsedRealtime() - at) * rate).toLong() else pos

    override fun getState(): State = State.Builder()
        .setAvailableCommands(Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD, Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_SET_SPEED_AND_PITCH, Player.COMMAND_GET_TRACKS,
        ).build())
        .setPlaylist(listOf(MediaItemData.Builder("page").setMediaItem(MediaItem.EMPTY)
            .setDurationUs(if (dur == C.TIME_UNSET) C.TIME_UNSET else dur * 1000).setIsSeekable(true).build()))
        .setPlayWhenReady(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        .setPlaybackState(if (waiting) Player.STATE_BUFFERING else Player.STATE_READY)
        .setContentPositionMs { now() }
        .setPlaybackParameters(PlaybackParameters(rate))
        .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
        .build()

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        pos = now(); at = SystemClock.elapsedRealtime()
        playing = playWhenReady
        send(if (playWhenReady) "play" else "pause")
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        pos = positionMs.coerceAtLeast(0); at = SystemClock.elapsedRealtime()
        send("seek:" + pos / 1000.0)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        pos = now(); at = SystemClock.elapsedRealtime()
        rate = playbackParameters.speed
        send("rate:$rate")
        return Futures.immediateVoidFuture()
    }
}
