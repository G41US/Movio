package com.g41us.movio

/**
 * A player site that streams any title by TMDB id. [web] sources only play in their own page
 * (shown straight away); the rest hand their stream to Movio's player. An empty [base] is
 * Movio's direct source.
 */
data class StreamSource(val name: String, val base: String, val web: Boolean = false, val hidden: Boolean = false) {
    val direct get() = base.isEmpty()

    fun url(kind: Kind, id: Int, s: Int, e: Int): String = if (name == "Server 6") (if (kind == Kind.MOVIE) "$base/$id" else "$base/$id/$s/$e")
        else if (kind == Kind.MOVIE) "$base/movie/$id" + query(movie = true) else when (name) {
        "Club" -> "$base/tv/$id-$s-$e"
        else -> "$base/tv/$id/$s/$e" + query(movie = false)
    }

    private fun query(movie: Boolean) = when (name) {
        "Vix" -> "?autoplay=true"
        "Server 4" -> "?autoPlay=true"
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
        StreamSource("Flixify", "https://vidflix.club", hidden = true),
        // New films in HD (the servers 4 and 6 of solarmoviesz.org), caught from their page into Movio's player.
        StreamSource("Server 4", "https://ythd.org/embed", hidden = true),
        StreamSource("Server 6", "https://cinemaos.tech/player", hidden = true),
        // FlixMovie's VIP server.
        StreamSource("VIP", "https://embed.vidsrc.si/embed", hidden = true),
    )

    /**
     * Which of the two goes first. Films from this year or last: Club (Main often has a cinema camera copy of
     * those, Club waits for a proper HD one). Everything older: Main, which has nearly all of it in HD.
     */
    fun first(kind: Kind, year: String?): String {
        val y = year?.take(4)?.toIntOrNull() ?: return "Main"
        return if (kind == Kind.MOVIE && y >= java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) - 1) "Club" else "Main"
    }
    fun second(kind: Kind, year: String?) = if (first(kind, year) == "Club") "Main" else "Club"
    /** What plays first: new films start on server 4 (HD), everything else as [first]. */
    fun lead(kind: Kind, year: String?) = order(kind, year).first()
    /** New films: server 4 and VIP first (HD), then Club and Main; server 6 (often a cinema copy) last. Everything else: Main, then Club. */
    fun order(kind: Kind, year: String?) = if (first(kind, year) == "Club") listOf("Server 4", "VIP", "Club", "Main", "Server 6") else listOf(first(kind, year), second(kind, year))
    /** Pages that only open for viewers coming from solarmoviesz.org (and gate play behind an ad window). */
    fun referer(name: String) = when (name) { "VIP" -> "https://flixmovie.cc/"; "Server 4", "Server 6" -> "https://solarmoviesz.org/"; else -> "https://braflix.at/" }

    /** Tried in order when a source can't play a title (or plays the wrong one). */
    val fallbackOrder = all.indices.filter { !all[it].web && !all[it].direct }.take(8) + all.indices.filter { all[it].direct }

    fun index(name: String?) = all.indexOfFirst { it.name == name }.takeIf { it >= 0 } ?: 0
}
