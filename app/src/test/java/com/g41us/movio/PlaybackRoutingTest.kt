package com.g41us.movio

import org.junit.Assert.*
import org.junit.Test

class PlaybackRoutingTest {
    @Test fun retiredProvidersStayOutOfEveryList() {
        val removed = setOf("Club", "Flixify", "Rift")
        val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR).toString()
        for (kind in listOf(Kind.MOVIE, Kind.TV)) for (date in listOf(null, "1999", year)) {
            for (anime in listOf(true,false)) {
                val order = Sources.order(kind,date,anime)
                assertTrue(order.isNotEmpty())
                assertEquals(order.distinct(), order)
                assertTrue(order.all { Sources.contains(it) })
                assertTrue(Sources.contains(Sources.first(kind,date)))
                assertTrue(Sources.contains(Sources.second(kind,date)))
                assertEquals(anime, order.first() == "Wave")
                assertEquals(order, SourcePlan(removed.toList()).order(order,"Club",emptySet(),emptySet(),"Rift"))
            }
        }
        assertTrue(Sources.all.none { it.name in removed })
        assertTrue(Source.HELPED.none { it in removed })
    }
}
