package com.g41us.movio

/** Only names from the installed app are accepted. No remote URLs or credentials. */
internal data class SourcePlan(val priority: List<String> = emptyList(), val disabled: Set<String> = emptySet()) {
    companion object {
        fun parse(text: String, known: Set<String>): SourcePlan {
            val rows = text.lineSequence().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.toList()
            val off = rows.filter { it.startsWith("-") }.map { it.drop(1).trim() }.filter { it in known }.toSet()
            return SourcePlan(rows.filter { it in known }.distinct(), off)
        }
    }

    fun order(defaults: List<String>, last: String?, failed: Set<String>, cooling: Set<String>, forced: String? = null): List<String> {
        val available = defaults.distinct().filterNot { it in disabled || it in failed }
        val ordered = (listOfNotNull(last) + priority + available).distinct().filter { it in available }
        val ranked = ordered.filterNot { it in cooling } + ordered.filter { it in cooling }
        // An explicit choice is allowed even when automatic selection is disabled.
        return if (forced != null && forced in defaults && forced !in failed) listOf(forced) + (ranked - forced) else ranked
    }
}

internal class HealthWindow {
    private val last = mutableMapOf<String, Pair<String, Long>>()
    private val until = mutableMapOf<String, Long>()
    fun failure(provider: String, title: String, now: Long) {
        val prior = last.put(provider, title to now)
        if (prior != null && prior.first != title && now - prior.second in 0 until 300_000L)
            until[provider] = now + 120_000L
    }
    fun success(provider: String) {
        last.remove(provider)
        until.remove(provider)
    }
    fun cooling(now: Long) = until.filterValues { it > now }.keys
}

internal data class ResumePoint(val key: String, val position: Long, val playing: Boolean) {
    fun forItem(item: String, duration: Long): Long? =
        if (item != key) null else position.coerceIn(0L, if (duration > 0) duration - 1 else Long.MAX_VALUE)
}

internal fun matchesRuntime(actual: Long, expected: Long): Boolean =
    actual <= 0L || (actual >= 150_000L && (expected <= 0L || kotlin.math.abs(actual - expected) <= expected * 0.30))
