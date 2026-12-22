package com.g41us.movio

/** Per player session. A missing film alone is not evidence of an outage. */
internal class PlaybackPolicy {
    private val failures = mutableMapOf<String, Pair<String, Long>>()
    private val until = mutableMapOf<String, Long>()
    fun failed(name: String, title: String, now: Long) {
        val last = failures.put(name, title to now)
        if (last != null && last.first != title && now - last.second < 300_000L)
            until[name] = now + 120_000L
    }

    fun ready(name: String) {
        failures.remove(name)
        until.remove(name)
    }

    fun order(names: List<String>, tried: Set<String>, disabled: Set<String>, now: Long): List<String> {
        val remaining = names.distinct().filterNot { it in tried || it in disabled }
        // A cooling source is still preferable to giving up entirely.
        return remaining.sortedBy { if ((until[it] ?: 0L) > now) 1 else 0 }
    }

    data class Switch(val key: String, val position: Long, val playing: Boolean)
    var pending: Switch? = null
    fun take(key: String): Switch? {
        val saved = pending
        pending = null
        return saved?.takeIf { it.key == key }
    }
}
