package com.g41us.movio

internal data class YoutubeFilm(val id: String, val title: String, val channel: String)

internal val nollywoodFilms = listOf(
    YoutubeFilm("qcHq_Kd13gI", "The Perfect Lie", "Omoni Oboli TV"),
    YoutubeFilm("InVf3C6-Gmo", "Unexpected Places", "Bimbo Ademoye TV"),
    YoutubeFilm("UyHIJ8xUk94", "Time Traveller", "RuthKadiri247"),
    YoutubeFilm("fQi4p_MDMsI", "Lessons of the Heart", "Uchenna Mbunabo Tv"),
    YoutubeFilm("5wTsoBB4Vx8", "Whatever It Takes", "Maurice Sam TV"),
    YoutubeFilm("mr28XqyK41s", "A Night in July", "Omoni Oboli TV"),
    YoutubeFilm("UCZz-qi4ORk", "Last Straw", "Bimbo Ademoye TV"),
    YoutubeFilm("gv-Q1h_5LjI", "Step Aside", "Uchenna Mbunabo Tv"),
    YoutubeFilm("lBpI2AimadM", "In Her Shoes", "Maurice Sam TV"),
    YoutubeFilm("7k5Lb9-8g4g", "The Third Party", "Omoni Oboli TV")
)

internal fun findNollywood(query: String): List<YoutubeFilm> {
    val q = query.trim()
    if (q.length < 2) return emptyList()
    return nollywoodFilms.filter {
        it.title.contains(q, true) || it.channel.contains(q, true) ||
            q.equals("Nollywood", true) || q.equals("YouTube", true)
    }
}
