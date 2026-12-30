package com.g41us.movio

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PlayerHandoffTest {
    @Test fun activityAdoptsPreparedCachedSource() = runBlocking {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val file = File(ctx.cacheDir, "activity-switch.mp4")
        inst.context.assets.open("switch-test.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
        val links = ctx.getSharedPreferences("movio_links", 0)
        val key = "${Kind.MOVIE.api}:8123456|Main"
        val saved = org.json.JSONObject().put("url", Uri.fromFile(file).toString())
            .put("hls", false).put("t", System.currentTimeMillis()).put("h", org.json.JSONObject())
        links.edit().putString(key, saved.toString()).commit()
        val intent = android.content.Intent(ctx, PlayerActivity::class.java)
            .putExtra("id", 8123456).putExtra("demo", true)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = inst.startActivitySync(intent) as PlayerActivity
        try {
            withContext(Dispatchers.Main) {
                fun findPlayer(view: android.view.View): androidx.media3.ui.PlayerView? {
                    if (view is androidx.media3.ui.PlayerView) return view
                    if (view is android.view.ViewGroup) {
                        for (i in 0 until view.childCount) findPlayer(view.getChildAt(i))?.let { return it }
                    }
                    return null
                }
                val surface = requireNotNull(findPlayer(activity.window.decorView))
                val original = surface.player as ExoPlayer
                val media = DefaultMediaSourceFactory(DefaultDataSource.Factory(ctx))
                    .createMediaSource(MediaItem.fromUri(Uri.fromFile(file)))
                assertTrue(original.prepareReplacement(media, 37000, 180000))
                activity.chooseSource(Sources.index("Main"))
                kotlinx.coroutines.withTimeout(20000) {
                    while (surface.player === original || surface.player?.playbackState != androidx.media3.common.Player.STATE_READY)
                        kotlinx.coroutines.delay(100)
                }
                val current = requireNotNull(surface.player)
                assertEquals(37000L, current.currentPosition)
                assertFalse(current.playWhenReady)
            }
        } finally {
            inst.runOnMainSync { activity.finish() }
            inst.waitForIdleSync()
            links.edit().remove(key).commit()
            file.delete()
        }
        Unit
    }

    @Test fun filtersDuplicateAndUnsafeAlternatives() {
        val p = Playable("https://example.org/one", emptyList(), mapOf("Authorization" to "test"))
        val data = org.json.JSONObject("""{"alternatives":["https://example.org/one",
            "http://example.org/two","file:///ignore","https://user:pw@example.org/test",
            {"url":"https://example.org/three"},"https://example.org/three"]}""")
        assertEquals(listOf(MediaOption("https://example.org/three")), p.withAlternatives(data).alternatives)
    }

    @Test fun preservePlaybackOnFailureAndSwitchOnSuccess() = runBlocking {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val file = File(ctx.cacheDir, "switch-test.mp4")
        inst.context.assets.open("switch-test.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
        withContext(Dispatchers.Main) {
            val old = ExoPlayer.Builder(ctx).build()
            val next = ExoPlayer.Builder(ctx).build()
            fun source(f: File) = DefaultMediaSourceFactory(DefaultDataSource.Factory(ctx))
                .createMediaSource(MediaItem.fromUri(Uri.fromFile(f)))
            try {
                assertTrue(old.prepareReplacement(source(file), 8000, 180000))
                old.play()
                assertFalse(next.prepareReplacement(source(File(ctx.cacheDir, "missing-test.mp4")), 0, 180000, 5000))
                assertTrue(old.playWhenReady)
                assertFalse(next.prepareReplacement(source(file), 0, 3600000))
                assertTrue(old.playWhenReady)
                old.pause()
                old.seekTo(47000)
                assertTrue(next.prepareReplacement(source(file), 1000, 180000))
                next.syncReplacement(old)
                assertFalse(next.playWhenReady)
                assertEquals(47000L, next.currentPosition)
                old.play()
                next.syncReplacement(old)
                assertTrue(next.playWhenReady)
            } finally {
                next.release()
                old.release()
                file.delete()
            }
        }
    }
}
