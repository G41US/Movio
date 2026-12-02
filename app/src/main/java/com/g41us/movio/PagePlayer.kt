package com.g41us.movio

import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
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
    /** Movio's subtitles for the film, offered in the CC menu like on Movio's own player (it draws them itself). */
    private var subs: List<Subtitle> = emptyList()
    private var groups: List<TrackGroup> = emptyList()
    private var chosen = -1
    private var params = TrackSelectionParameters.DEFAULT

    fun setSubs(list: List<Subtitle>, lang: String) {
        if (list == subs) return
        val was = subs.getOrNull(chosen)?.url
        subs = list
        groups = list.mapIndexed { i, s ->
            TrackGroup("sub$i", Format.Builder().setId(s.url).setLabel(s.label).setLanguage(s.lang)
                .setSampleMimeType(if (s.srt) MimeTypes.APPLICATION_SUBRIP else MimeTypes.TEXT_VTT).build())
        }
        chosen = list.indexOfFirst { it.url == was }.takeIf { it >= 0 }
            ?: if (lang == "off") -1 else list.indexOfFirst { it.lang.startsWith(lang) }
        invalidateState()
    }

    private fun tracks(): Tracks = Tracks(groups.mapIndexed { i, g ->
        Tracks.Group(g, false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(i == chosen && !params.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)))
    })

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
            Player.COMMAND_SET_SPEED_AND_PITCH, Player.COMMAND_GET_TRACKS, Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS,
        ).build())
        .setPlaylist(listOf(MediaItemData.Builder("page").setMediaItem(MediaItem.EMPTY)
            .setDurationUs(if (dur == C.TIME_UNSET) C.TIME_UNSET else dur * 1000).setIsSeekable(true).setTracks(tracks()).build()))
        .setTrackSelectionParameters(params)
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

    override fun handleSetTrackSelectionParameters(trackSelectionParameters: TrackSelectionParameters): ListenableFuture<*> {
        params = trackSelectionParameters
        groups.indexOfFirst { params.overrides.containsKey(it) }.takeIf { it >= 0 }?.let { chosen = it }
        // The override is only how the menu says which; the choice itself is kept in [chosen].
        params = params.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT).build()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        pos = now(); at = SystemClock.elapsedRealtime()
        rate = playbackParameters.speed
        send("rate:$rate")
        return Futures.immediateVoidFuture()
    }
}
