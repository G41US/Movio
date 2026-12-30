package com.g41us.movio

/**
 * A player site that streams any title by TMDB id. [web] sources only play in their own page
 * (shown straight away); the rest hand their stream to Movio's player. An empty [base] is
 * Movio's direct source.
 */
data class StreamSource(val name: String, val base: String, val web: Boolean = false, val hidden: Boolean = false) {
    val direct get() = base.isEmpty()

    fun url(kind: Kind, id: Int, s: Int, e: Int): String = if (name == "Swift") (if (kind == Kind.MOVIE) "$base/$id" else "$base/$id/$s/$e")
        else if (kind == Kind.MOVIE) "$base/movie/$id" + query(movie = true) else "$base/tv/$id/$s/$e" + query(movie = false)

    private fun query(movie: Boolean) = when (name) {
        "Vix" -> "?autoplay=true"
        "Prime" -> "?autoPlay=true"
        "Braflix" -> if (movie) "" else "?autonext=1&ds_lang=en"
        else -> ""
    }
}

/** Sources that play in Movio's own player. */
object Sources {
    val all = listOf(
        StreamSource("Main", "https://player.vidzee.wtf/embed"),
        StreamSource("Mist", "https://play.xpass.top/e", hidden = true),
        StreamSource("Nero", "https://vidfast.pro", hidden = true),
        StreamSource("Azute", "https://vidrock.to", hidden = true),
        // Echo: vidsrc.su (from fmhy's list), caught from its page; plays The Boondocks and films the others miss.
        StreamSource("Echo", "https://vidsrc.su", hidden = true),
        // New films in HD (the servers 4 and 6 of solarmoviesz.org), caught from their page into Movio's player.
        StreamSource("Prime", "https://ythd.org/embed", hidden = true),
        StreamSource("Swift", "https://cinemaos.tech/player", hidden = true),
        // Amber: the finder flaxmovies.xyz uses, handed over by Movio's helper as a plain stream.
        StreamSource("Amber", "https://movio-helper.g41us-jarvis.workers.dev/amber", hidden = true),
        // Nova: nxsha's finder (MovieBox's plain HD files and more), handed over by Movio's helper.
        StreamSource("Nova", "https://movio-helper.g41us-jarvis.workers.dev/nova"),
        // Goo: goojara's copies (it has shows the others lack, e.g. The Boondocks); Wootly's file, fetched by the app itself.
        StreamSource("Goo", "https://movio-helper.g41us-jarvis.workers.dev/goo"),
        // FlixMovie's VIP server.
        StreamSource("VIP", "https://embed.vidsrc.si/embed", hidden = true),
        // Anime only (AnimeWave's sources): subtitled and English-dubbed, by AniList id. Listed on anime titles.
        StreamSource("Wave", "https://vidnest.fun", hidden = true),
        StreamSource("Wave Dub", "https://vidnest.fun", hidden = true),
    )

    fun contains(name: String) = all.any { it.name == name }

    // Keep age-based ordering independent of any particular provider.
    fun isRecent(year: String?): Boolean {
        val y = year?.take(4)?.toIntOrNull() ?: return false
        return y >= java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) - 1
    }

    fun first(kind: Kind, year: String?) = "Main"
    fun second(kind: Kind, year: String?) = "Nova"
    fun lead(kind: Kind, year: String?, anime: Boolean = false) = order(kind, year, anime).first()

    fun order(kind: Kind, year: String?, anime: Boolean = false): List<String> {
        val normal = if (kind == Kind.MOVIE && isRecent(year))
            listOf("Amber", "Prime", "Swift", "VIP", "Main", "Echo", "Nova", "Goo")
        else listOf("Main", "Echo", "Nova", "Goo")
        return if (anime) listOf("Wave") + normal + "Wave Dub" else normal
    }
    /** Pages that only open for viewers coming from solarmoviesz.org (and gate play behind an ad window). */
    fun referer(name: String) = when (name) { "VIP" -> "https://flixmovie.cc/"; "Prime", "Swift" -> "https://solarmoviesz.org/"; else -> "https://braflix.at/" }

    /** Tried in order when a source can't play a title (or plays the wrong one). */
    val fallbackOrder = all.indices.filter { !all[it].web && !all[it].direct }.take(8) + all.indices.filter { all[it].direct }

    fun index(name: String?) = all.indexOfFirst { it.name == name }.takeIf { it >= 0 } ?: 0
}
