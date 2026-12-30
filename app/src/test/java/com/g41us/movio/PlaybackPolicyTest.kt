package com.g41us.movio

import org.junit.Test
import org.junit.Assert.*

class PlaybackPolicyTest {
    @Test fun exhaustsDistinctSourcesWithoutRetryLimit() {
        val names = (1..15).map { "s$it" }
        val p = PlaybackPolicy()
        val seen = mutableSetOf<String>()
        repeat(15) {
            val next = p.order(names + names, seen, emptySet(), 0).first()
            assertTrue(seen.add(next))
        }
        assertTrue(p.order(names, seen, emptySet(), 0).isEmpty())
    }
    @Test fun coolingRequiresDifferentTitlesAndExpires() {
        val p = PlaybackPolicy()
        val names = listOf("a", "b")
        fun first(at: Long) = p.order(names, emptySet(), emptySet(), at).first()
        p.failed("a", "x", 1)
        p.failed("a", "x", 2)
        assertEquals("a", first(3))
        p.failed("a", "y", 4)
        assertEquals("b", first(5))
        assertEquals(listOf("a"), p.order(names, emptySet(), setOf("b"), 5))
        assertEquals("a", first(120004))
        p.ready("a")
        assertEquals("a", first(6))
    }
    @Test fun distinguishMediaFromWebAndApiResponses() {
        fun checkType(body: String) = MovieChecks.classify(body.toByteArray()).mime
        assertEquals(androidx.media3.common.MimeTypes.APPLICATION_M3U8, checkType("#EXTM3U\n#EXT-X-VERSION:3"))
        assertEquals("video/mp4", checkType("0000ftypisom"))
        assertNull(checkType("<html>player</html>"))
        assertNull(checkType("""{"source":"video.mp4"}"""))
        assertNull(checkType(""))
    }
    @Test fun switchIsOneShotAndEpisodeScoped() {
        val p = PlaybackPolicy()
        val s = PlaybackPolicy.Switch("ep1", 12000L, false)
        p.pending = s
        assertEquals(s, p.take("ep1"))
        assertNull(p.take("ep1"))
        p.pending = s
        assertNull(p.take("ep2"))
    }
}
