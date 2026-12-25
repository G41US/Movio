package com.g41us.movio

/**
 * A player site that streams any title by TMDB id. [web] sources only play in their own page
 * (shown straight away); the rest hand their stream to Movio's player. An empty [base] is
 * Movio's direct source.
 */
data class StreamSource(val name: String, val base: String, val web: Boolean = false, val hidden: Boolean = false) {
    val direct get() = base.isEmpty()

    fun url(kind: Kind, id: Int, s: Int, e: Int): String = if (name == "Swift") (if (kind == Kind.MOVIE) "$base/$id" else "$base/$id/$s/$e")
        else if (kind == Kind.MOVIE) "$base/movie/$id" + query(movie = true) else when (name) {
        "Club" -> "$base/tv/$id-$s-$e"
        else -> "$base/tv/$id/$s/$e" + query(movie = false)
    }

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
        // The two you see: Club (proper HD copies of new films) and Main (nearly everything, in HD).
        StreamSource("Club", "https://moviesapi.to"),
        StreamSource("Main", "https://player.vidzee.wtf/embed"),
        // Backups, used by themselves only when both of those can't play a title.
        StreamSource("Mist", "https://play.xpass.top/e", hidden = true),
        StreamSource("Nero", "https://vidfast.pro", hidden = true),
        StreamSource("Azute", "https://vidrock.to", hidden = true),
        // Echo: vidsrc.su (from fmhy's list), caught from its page; plays The Boondocks and films the others miss.
        StreamSource("Echo", "https://vidsrc.su", hidden = true),
        // Rift: embed.vidrift.net (7movies' player), caught from its page; has new films in English with clean copies.
        StreamSource("Rift", "https://embed.vidrift.net/embed"),
        // Joy: cinejoy.pk (from tbcpl's list); its stream links only work inside its own page, so it plays there.
        StreamSource("Joy", "https://cinejoy.pk/watch", hidden = true),
        StreamSource("Flixify", "https://vidflix.club", hidden = true),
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

    /**
     * Which of the two goes first. Films and series from this year or last: Club (Main often has a cinema camera copy of
     * those, Club waits for a proper HD one). Everything older: Main, which has nearly all of it in HD.
     */
    fun first(kind: Kind, year: String?): String {
        val y = year?.take(4)?.toIntOrNull() ?: return "Main"
        return if (y >= java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) - 1) "Club" else "Main"
    }
    fun second(kind: Kind, year: String?) = if (first(kind, year) == "Club") "Main" else "Club"
    /** What plays first: new films start on Prime (HD), everything else as [first]. */
    fun lead(kind: Kind, year: String?, anime: Boolean = false) = order(kind, year, anime).first()
    /** New films: Rift (clean English copies), then Amber, Prime, Swift, VIP, Club and Main. New series: Club, then Main. Everything else: Main, then Club. */
    fun order(kind: Kind, year: String?, anime: Boolean = false): List<String> = if (anime) listOf("Wave") + order(kind, year) + "Wave Dub" else if (kind == Kind.MOVIE && first(kind, year) == "Club") listOf("Rift", "Amber", "Prime", "Swift", "VIP", "Club", "Main", "Echo", "Joy", "Nova", "Goo") else listOf(first(kind, year), second(kind, year), "Echo", "Rift", "Joy", "Nova", "Goo")
    /** Pages that only open for viewers coming from solarmoviesz.org (and gate play behind an ad window). */
    fun referer(name: String) = when (name) { "VIP" -> "https://flixmovie.cc/"; "Prime", "Swift" -> "https://solarmoviesz.org/"; else -> "https://braflix.at/" }

    /** Tried in order when a source can't play a title (or plays the wrong one). */
    val fallbackOrder = all.indices.filter { !all[it].web && !all[it].direct }.take(8) + all.indices.filter { all[it].direct }

    fun index(name: String?) = all.indexOfFirst { it.name == name }.takeIf { it >= 0 } ?: 0
}
