package com.g41us.movio

import org.junit.Assert.*
import org.junit.Test

class SourcePlanTest {
    @Test fun remembersWorkingChoiceAndHonorsPolicy() {
        val names = listOf("A","B","C","D")
        val plan = SourcePlan.parse("# Movio playback v1\nC\n-B\nunknown\nC", names.toSet())
        assertEquals(listOf("D","C","A"), plan.order(names, "D", emptySet(), emptySet()))
        assertEquals(listOf("A","C"), plan.order(names, "B", setOf("D"), setOf("C")))
        assertEquals(listOf("B","C","A","D"), plan.order(names, null, emptySet(), emptySet(), "B"))
    }
    @Test fun triesEachAvailableOptionOnce() {
        val names = (1..18).map { "source $it" }
        val seen = mutableSetOf<String>()
        repeat(18) { assertTrue(seen.add(SourcePlan().order(names + names, null, seen, emptySet()).first())) }
        assertTrue(SourcePlan().order(names, null, seen, emptySet()).isEmpty())
    }
    @Test fun cooldownRequiresDifferentTitles() {
        val h = HealthWindow()
        h.failure("A", "x", 1)
        h.failure("A", "x", 2)
        assertTrue(h.cooling(3).isEmpty())
        h.failure("A","y",4)
        assertTrue("A" in h.cooling(5))
        assertTrue(h.cooling(120004).isEmpty())
        h.success("A")
        assertTrue(h.cooling(6).isEmpty())
    }
    @Test fun earlyAndLateSwitchesStayOnSameEpisode() {
        val p = ResumePoint("episode1", 9000, false)
        assertEquals(9000L, p.forItem("episode1", 200000))
        assertNull(p.forItem("episode2", 200000))
        assertEquals(5999L, p.forItem("episode1", 6000))
        assertFalse(p.playing)
    }
    @Test fun rejectsClipsAndRuntimeMismatches() {
        assertFalse(matchesRuntime(10000,0))
        assertFalse(matchesRuntime(200000,6000000))
        assertTrue(matchesRuntime(6100000,6000000))
    }
}
