package com.g41us.movio

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.clickable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** A free-to-air channel (from iptv-org; Movio's lists keep only ones that answered in the last check). */
data class Match(val id: String, val league: String, val home: String, val away: String, val homeLogo: String?, val awayLogo: String?,
                 val live: Boolean, val startsAt: Long, val score: String, val minute: String = "", val group: String = "Football") {
    val time: String get() = java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(startsAt * 1000))
    /** Plays like a channel; the "football:" link is swapped for a fresh stream when it's tuned. */
    val channel get() = Channel("m$id", "$home vs $away", homeLogo, "football:$id", listOf("sports"), null, null)
}

/** The big way into football (or other sports): live count and a strip of crests from today's games. */
@Composable
fun FootballBanner(matches: List<Match>, title: String, sub: String, colors: List<Color> = listOf(Color(0xFF0E6B3A), Color(0xFF0B3D2A), Color(0xFF101418)), onClick: () -> Unit) {
    val tv = LocalTv.current
    val live = matches.count { it.live }
    var on by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(if (tv) 170.dp else 132.dp).clip(RoundedCornerShape(20.dp))
        .background(if (on) Brush.linearGradient(listOf(Color.White, Color.White)) else Brush.linearGradient(colors))
        .border(1.dp, Edge, RoundedCornerShape(20.dp)).onFocusChanged { on = it.hasFocus }.tappableCard(RoundedCornerShape(20.dp), onClick).padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            if (live > 0) Text(tf("● {1} LIVE NOW", live), fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, style = jakarta(),
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xFFE5383B)).padding(horizontal = 8.dp, vertical = 3.dp))
            Spacer(Modifier.height(8.dp))
            Text(title, fontSize = if (tv) 30.sp else 24.sp, fontWeight = FontWeight.ExtraBold, color = if (on) Ink else Color.White, style = jakarta())
            Text(sub, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (on) Ink.copy(alpha = .65f) else Soft, style = jakarta(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val crests = matches.flatMap { listOfNotNull(it.homeLogo, it.awayLogo) }.distinct().take(if (tv) 6 else 3)
        Row(horizontalArrangement = Arrangement.spacedBy((-10).dp)) {
            crests.forEach { NetImage(it, null, Modifier.size(if (tv) 56.dp else 40.dp).clip(CircleShape).background(Color(0xFF1C2A22)).padding(7.dp)) }
        }
        Spacer(Modifier.width(16.dp))
        Text("›", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = if (on) Ink else Color.White)
    }
}

/** Live Sports' tabs after Football, in this order when they have games. */
val SPORT_TABS = listOf("Basketball", "American Football", "Hockey", "Baseball", "MMA & Boxing", "Motorsport")

/** A sport to pick inside Live Sports: its name, how many games are live and today, and some of its teams' crests. */
@Composable
fun SportTile(name: String, games: List<Match>, modifier: Modifier, onClick: () -> Unit) {
    val tv = LocalTv.current
    var on by remember { mutableStateOf(false) }
    val live = games.count { it.live }
    Column(modifier.height(if (tv) 150.dp else 128.dp).clip(RoundedCornerShape(16.dp)).background(if (on) Color.White else Glass).border(1.dp, Edge, RoundedCornerShape(16.dp))
        .onFocusChanged { on = it.hasFocus }.tappableCard(RoundedCornerShape(16.dp), onClick).padding(16.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Text(t(name), fontSize = if (tv) 20.sp else 18.sp, fontWeight = FontWeight.ExtraBold, color = if (on) Ink else Color.White, style = jakarta(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
            games.flatMap { listOfNotNull(it.homeLogo, it.awayLogo) }.distinct().take(5).forEach {
                NetImage(it, null, Modifier.size(34.dp).clip(CircleShape).background(Color(0xFF22262E)).padding(5.dp))
            }
        }
        Text(if (live > 0) tf("{1} live · {2} today", live, games.size) else tf("{1} today", games.size), fontSize = 13.sp, fontWeight = FontWeight.Bold,
            color = if (live > 0) Color(0xFFE5383B) else if (on) Ink.copy(alpha = .6f) else Soft, style = jakarta())
    }
}

/** A match: both crests, names, and the score (live) or kick-off time. */
@Composable
fun MatchCard(m: Match, modifier: Modifier, onClick: () -> Unit) {
    val tv = LocalTv.current
    // The focused card turns white (dark text), so it's easy to see where you are on a TV.
    var on by remember { mutableStateOf(false) }
    val ink = if (on) Ink else Color.White
    Column(modifier.then(if (tv) Modifier.heightIn(min = 140.dp) else Modifier).clip(RoundedCornerShape(16.dp)).background(if (on) Color.White else Glass).border(1.dp, Edge, RoundedCornerShape(16.dp))
        .onFocusChanged { on = it.hasFocus }.tappableCard(RoundedCornerShape(16.dp), onClick).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(m.league, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (on) Ink.copy(alpha = .6f) else Muted, style = jakarta(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (m.live && m.minute.isNotEmpty()) Text(m.minute, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, color = if (on) Ink else Color(0xFFE5383B), style = jakarta(), modifier = Modifier.padding(end = 6.dp))
            if (m.live) Text("LIVE", fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, style = jakarta(),
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xFFE5383B)).padding(horizontal = 6.dp, vertical = 2.dp))
        }
        Spacer(Modifier.height(10.dp))
        listOf(m.home to m.homeLogo, m.away to m.awayLogo).forEachIndexed { i, (name, logo) ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
                if (m.homeLogo != null || m.awayLogo != null) {
                    Box(Modifier.size(26.dp)) { if (logo != null) NetImage(logo, null, modifier = Modifier.fillMaxSize()) }
                    Spacer(Modifier.width(10.dp))
                }
                // TV: no scores, so full team names fit (wrapping if needed).
                Text(name, fontSize = if (tv) 13.sp else 14.sp, fontWeight = FontWeight.Bold, color = ink, style = jakarta(), maxLines = if (tv) 2 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (m.live) Text(m.score.split("-").getOrNull(i)?.trim().orEmpty(), fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, color = ink, style = jakarta())
            }
        }
        if (!m.live) { Spacer(Modifier.height(6.dp)); Text(tf("Starts at {1}", m.time), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (on) Ink.copy(alpha = .6f) else Soft, style = jakarta()) }
    }
}

/** "Stream 1 · 1080p"… for a match: found when the card is opened, best first. */
@Composable
fun StreamPicker(m: Match, onDismiss: () -> Unit, onPick: (Live.Stream) -> Unit) {
    var streams by remember { mutableStateOf<List<Live.Stream>?>(null) }
    LaunchedEffect(m.id) { streams = Live.streams(m) }
    androidx.compose.ui.window.Dialog(onDismiss) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Panel).padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("${m.home} vs ${m.away}", fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, style = jakarta())
            val l = streams
            when {
                l == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), color = Violet, strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp)); Text(t("Finding streams…"), fontSize = 14.sp, color = Soft, style = jakarta())
                }
                l.isEmpty() -> Text(t("No stream for this match right now"), fontSize = 14.sp, color = Soft, style = jakarta())
                else -> l.forEachIndexed { i, st ->
                    var on by remember { mutableStateOf(false) }
                    val fr = remember { FocusRequester() }
                    if (i == 0) LaunchedEffect(Unit) { runCatching { fr.requestFocus() } }
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (on) Color.White else Color.White.copy(alpha = .08f))
                        .focusRequester(fr).onFocusChanged { on = it.hasFocus }.clickable { onPick(st) }.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(tf("Stream {1}", i + 1), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = if (on) Ink else Color.White, style = jakarta(), modifier = Modifier.weight(1f))
                        Text(st.label, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, color = if (on) Ink else Violet, style = jakarta())
                    }
                }
            }
        }
    }
}

data class Channel(val id: String, val name: String, val logo: String?, val url: String, val cats: List<String>, val referrer: String?, val ua: String?) {
    fun json(): JSONObject = JSONObject().put("id", id).put("n", name).put("l", logo ?: JSONObject.NULL).put("u", url)
        .put("c", JSONArray(cats)).apply { referrer?.let { put("r", it) }; ua?.let { put("a", it) } }

    companion object {
        fun from(o: JSONObject) = Channel(
            o.getString("id"), o.getString("n"), o.optString("l").takeIf { it.startsWith("http") }, o.getString("u"),
            o.optJSONArray("c")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            o.optString("r").ifBlank { null }, o.optString("a").ifBlank { null },
        )
    }
}

object Live {
    private const val BASE = "https://g41us.github.io/Movio/live"
    class Index(val total: Int, val countries: List<Triple<String, String, Int>>, val cats: Set<String>)
    @Volatile private var index: Index? = null
    private val lists = HashMap<String, List<Channel>>()

    private fun read(path: String): String? = runCatching {
        val c = URL("$BASE/$path").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 15_000; c.useCaches = false
        try { if (c.responseCode == 200) c.inputStream.bufferedReader().use { it.readText() } else null } finally { c.disconnect() }
    }.getOrNull()

    suspend fun index(): Index? = index ?: withContext(Dispatchers.IO) {
        val o = read("index.json")?.let { JSONObject(it) } ?: return@withContext null
        val cs = o.getJSONArray("countries")
        val cats = o.getJSONArray("categories")
        Index(o.optInt("total"), (0 until cs.length()).map { cs.getJSONObject(it).let { c -> Triple(c.getString("code"), c.getString("name"), c.getInt("n")) } },
            (0 until cats.length()).map { cats.getJSONObject(it).getString("id") }.toSet()).also { index = it }
    }

    suspend fun channels(path: String): List<Channel> = lists[path] ?: withContext(Dispatchers.IO) {
        val a = read(path)?.let { JSONArray(it) } ?: return@withContext emptyList()
        (0 until a.length()).map { Channel.from(a.getJSONObject(it)) }.also { lists[path] = it }
    }

    fun myCountry(): String {
        val tz = java.util.TimeZone.getDefault().id
        return mapOf("Africa/Lagos" to "NG", "Africa/Accra" to "GH", "Africa/Nairobi" to "KE", "Africa/Johannesburg" to "ZA", "Europe/London" to "UK", "Europe/Paris" to "FR")[tz]
            ?: java.util.Locale.getDefault().country.ifBlank { "US" }.uppercase()
    }
    fun flag(cc: String) = "https://flagcdn.com/w40/${if (cc == "UK") "gb" else cc.lowercase()}.png"

    // Favourites, kept on this device.
    private fun favPrefs(c: Context) = c.getSharedPreferences("movio_live", Context.MODE_PRIVATE)
    fun favs(c: Context): List<Channel> = runCatching { JSONArray(favPrefs(c).getString("fav", "[]")).let { a -> (0 until a.length()).map { Channel.from(a.getJSONObject(it)) } } }.getOrDefault(emptyList())
    fun isFav(c: Context, ch: Channel) = favs(c).any { it.id == ch.id }
    fun toggleFav(c: Context, ch: Channel): Boolean {
        val l = favs(c).toMutableList()
        val on = l.none { it.id == ch.id }
        if (on) l.add(0, ch) else l.removeAll { it.id == ch.id }
        favPrefs(c).edit().putString("fav", JSONArray(l.map { it.json() }).toString()).apply()
        return on
    }

    /** The channel list the player can move through (kept here rather than squeezed into an Intent). */
    var queue: List<Channel> = emptyList()
    /** Today's football with a stream (live first), from Movio's helper. */
    suspend fun football(): List<Match>? = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL("$HELPER/football/list").openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 10000
            val a = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getJSONArray("list")
            (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
                Match(o.getString("id"), o.optString("league"), o.optString("home"), o.optString("away"), o.optString("homeLogo").ifBlank { null },
                    o.optString("awayLogo").ifBlank { null }, o.optString("status") == "live", o.optLong("startsAt"), o.optString("score").takeIf { it.any(Char::isDigit) }.orEmpty(), o.optString("minute"))
            }
        }.getOrNull()
    }

    /** One way to watch a match: a playlist, and the page it must look like it's coming from (strmfree only). */
    data class Stream(val label: String, val url: String, val referrer: String?)

    /** Today's other sports (buffstreams via Movio's helper), as match cards: id is the game's page. */
    suspend fun sports(): List<Match>? = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL("$HELPER/sports/list").openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 15000
            val a = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getJSONArray("list")
            (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
                Match(o.getString("url"), o.optString("sport"), o.optString("home"), o.optString("away"), o.optString("homeLogo").ifBlank { null }.takeIf { it != "null" },
                    o.optString("awayLogo").ifBlank { null }.takeIf { it != "null" }, o.optBoolean("live"), o.optLong("startsAt"), "", o.optString("status"), o.optString("group").ifBlank { "Other" })
            }
        }.getOrNull()
    }

    /** A match's streams, best first: strmfree's (1080p, 4K, 720p; opened from this device, since it turns Movio's helper away), then arena4football's 720p. */
    suspend fun streams(m: Match): List<Stream> = withContext(Dispatchers.IO) {
        val get = { u: String, ref: String? -> (URL(u).openConnection() as HttpURLConnection).run {
            connectTimeout = 8000; readTimeout = 10000; setRequestProperty("User-Agent", UA_LIVE); ref?.let { setRequestProperty("Referer", it) }
            inputStream.bufferedReader().use { it.readText() } } }
        val enc = { s: String -> java.net.URLEncoder.encode(s, "UTF-8") }
        val o = runCatching { JSONObject(get(if (m.id.startsWith("http")) "$HELPER/sports/streams?u=${enc(m.id)}" else "$HELPER/football/streams/${m.id}?home=${enc(m.home)}&away=${enc(m.away)}", null)) }.getOrNull() ?: return@withContext emptyList()
        val arena = o.optJSONArray("streams")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).let { s -> Stream(s.optString("label"), s.getString("url"), null) } } }.orEmpty()
        val sf = o.optString("sf").takeIf { it.startsWith("http") }?.let { embed -> runCatching {
            val page = get(embed, "https://goalzuzu.com/")
            val key = Regex("const STREAM_KEY = '([^']+)'").find(page)!!.groupValues[1]
            val tok = JSONObject(Regex("const _0x = (\\{.*?\\});").find(page)!!.groupValues[1])
            val host = URL(embed).let { "${it.protocol}://${it.host}" }
            val server = runCatching { JSONObject(get("$host/get-stream-key/$key", embed)).optString("server_name") }.getOrDefault("")
            val dir = when (server) { "externalcdn" -> "live-externalcdn"; "", "origin" -> "live"; else -> "live-cdn" }
            kotlinx.coroutines.coroutineScope {
                tok.keys().asSequence().toList().map { v -> async {
                    val t = tok.getJSONObject(v)
                    val u = "$host/$dir/$v/index.m3u8?_t=${t.optString("_t")}&_ta=${t.optString("_ta")}&_e=${t.optString("_e")}&_s=${t.optString("_s")}&_sa=${t.optString("_sa")}"
                    val q = Regex("^(\\d+p)").find(v.removePrefix(key))?.groupValues?.get(1) ?: return@async null
                    if (runCatching { get(u, embed).contains("#EXTINF") }.getOrDefault(false)) Stream(if (q == "2160p") "4K" else q, u, embed) else null
                } }.awaitAll().filterNotNull()
            }.sortedBy { listOf("1080p", "4K", "720p").indexOf(it.label).let { r -> if (r < 0) 9 else r } }
        }.getOrNull() }.orEmpty()
        sf + arena
    }

    fun play(c: Context, list: List<Channel>, i: Int) {
        queue = list
        c.startActivity(Intent(c, LivePlayerActivity::class.java).putExtra("i", i))
    }
}

private val LIVE_CATS = listOf("news", "sports", "movies", "entertainment", "music", "kids", "documentary", "religious", "general")

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LiveScreen() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var index by remember { mutableStateOf<Live.Index?>(null) }
    var failed by remember { mutableStateOf(false) }
    var cc by rememberSaveableString("liveCc2", "ALL")
    var cat by rememberSaveableString("liveCat", "")
    // Not saved: opening Live TV always starts on the channels, with the football card on top.
    // "football" or "sports" while one of those pages is open, null on the channels.
    var page by remember { mutableStateOf<String?>(null) }
    val football = page != null
    // Inside Live Sports: the sport tab picked (null shows every sport to choose from).
    var sport by remember { mutableStateOf<String?>(null) }
    androidx.activity.compose.BackHandler(football && sport == null) { page = null }
    androidx.activity.compose.BackHandler(sport != null) { sport = null }
    LaunchedEffect(Unit) { if (cat == "football") cat = "" }
    var choosing by remember { mutableStateOf<Match?>(null) }
    // Opening the football page puts the remote on its first match (the card you pressed is gone).
    val firstMatch = remember { FocusRequester() }
    LaunchedEffect(page, sport) { if (page != null) { delay(150); runCatching { firstMatch.requestFocus() } } }
    var query by remember { mutableStateOf("") }
    var list by remember { mutableStateOf<List<Channel>?>(null) }
    var favs by remember { mutableStateOf(Live.favs(ctx)) }
    var picking by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { index = Live.index(); failed = index == null }
    // Live football: today's matches with a stream, refreshed every minute for scores.
    var matches by remember { mutableStateOf<List<Match>>(emptyList()) }
    LaunchedEffect(Unit) { while (true) { Live.football()?.let { matches = it }; delay(60_000) } }
    // Other live sports (NBA, NFL, NHL, MMA, F1…), same kind of cards.
    var games by remember { mutableStateOf<List<Match>>(emptyList()) }
    LaunchedEffect(Unit) { while (true) { Live.sports()?.let { games = it }; delay(60_000) } }
    val idx = index
    var limit by remember(cc, cat, query) { mutableIntStateOf(120) }
    LaunchedEffect(idx, cc) {
        if (idx == null) return@LaunchedEffect
        if (cc != "ALL" && idx.countries.none { it.first == cc }) cc = "US"
        list = null
        list = Live.channels(if (cc == "ALL") "all.json" else "c/${cc.lowercase()}.json")
    }
    val wide = LocalWide.current
    val tvBar = LocalTopBar.current
    val grid = rememberLazyGridState()
    LazyVerticalGrid(
        if (LocalTv.current) (if (football) GridCells.Fixed(4) else GridCells.Adaptive(TvCard - 16.dp)) else GridCells.Adaptive(if (wide) 170.dp else 108.dp), Modifier.fillMaxSize().dpadScroll(grid), state = grid,
        contentPadding = PaddingValues(start = Gutter, end = GutterEnd, top = if (tvBar != null) 0.dp else barSpace(), bottom = dockSpace()),
        horizontalArrangement = Arrangement.spacedBy(if (LocalTv.current) 16.dp else 12.dp, Alignment.Start), verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        if (tvBar != null) item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.bleed(Gutter, GutterEnd)) { tvBar() } }
        if (idx == null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                if (failed) Message("Live TV is getting ready", "Try again in a few minutes.", "Try again") { failed = false; index = null }
                else Box(Modifier.fillMaxWidth().padding(60.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Violet) }
            }
            return@LazyVerticalGrid
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("Live TV", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, style = jakarta(), modifier = Modifier.weight(1f))
                    Text(tf("{1} channels", idx.total), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Muted, style = jakarta())
                }
                if (!LocalTv.current) Row(
                    Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(15.dp)).background(Glass).border(1.dp, Edge, RoundedCornerShape(15.dp)).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(painterResource(R.drawable.ic_search), null, tint = Muted, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) Text("Find a channel", color = Muted, fontSize = 15.sp, style = jakarta())
                        BasicTextField(query, { query = it }, singleLine = true, textStyle = TextStyle(color = Color.White, fontSize = 15.sp, fontFamily = Jakarta),
                            cursorBrush = SolidColor(Violet), modifier = Modifier.fillMaxWidth())
                    }
                }
                // All, then quick picks in alphabetical order (the full list is under "All countries").
                val top = (listOf(cc, Live.myCountry(), "NG", "GH", "KE", "ZA", "US", "UK", "FR")).distinct()
                    .mapNotNull { c -> idx.countries.firstOrNull { it.first == c } }.sortedBy { it.second }
                Box(Modifier.bleed(Gutter, GutterEnd)) {
                    LazyRow(Modifier.tvEdgeFade(), contentPadding = PaddingValues(start = Gutter, end = GutterEnd), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { Chip(t("All"), cc == "ALL") { cc = "ALL" } }
                        items(top, key = { it.first }) { c -> Chip(c.second, cc == c.first) { cc = c.first } }
                        item { Chip(t("All countries") + " ›", false) { picking = true } }
                    }
                }
                Box(Modifier.bleed(Gutter, GutterEnd)) {
                    LazyRow(Modifier.tvEdgeFade(), contentPadding = PaddingValues(start = Gutter, end = GutterEnd), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { Chip(t("All"), cat.isEmpty() && !football) { cat = ""; page = null } }
                        items(LIVE_CATS.filter { it in idx.cats }, key = { it }) { c -> Chip(t(c.replaceFirstChar { it.uppercase() }), cat == c && !football) { cat = c; page = null } }
                    }
                }
                if (!football && (matches.isNotEmpty() || games.isNotEmpty()) && query.isBlank()) {
                    Spacer(Modifier.height(18.dp))
                    FootballBanner(matches + games, t("Live Sports"), t("Football, NBA, NFL, NHL, MMA, F1 and more")) { page = "sports"; sport = null }
                }
                if (favs.isNotEmpty() && query.isBlank()) {
                    Box(Modifier.bleed(Gutter, GutterEnd)) { SectionTitle("Favourites") }
                    Box(Modifier.bleed(Gutter, GutterEnd)) {
                        LazyRow(Modifier.tvEdgeFade(), contentPadding = PaddingValues(start = Gutter, end = GutterEnd), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(favs, key = { "f" + it.id }) { ch -> Box(Modifier.width(if (LocalTv.current) TvCard else if (wide) 170.dp else 116.dp)) { ChannelTile(ch, true, { Live.play(ctx, favs, favs.indexOf(ch)) }) { Live.toggleFav(ctx, ch); favs = Live.favs(ctx) } } }
                        }
                    }
                }
            }
        }
        val l = list
        if (football) {
            // Every sport with games today, football first, then the usual order.
            val groups = (listOf("Football").filter { matches.isNotEmpty() } + SPORT_TABS.filter { g -> games.any { it.group == g } } + games.map { it.group }.distinct().filter { it !in SPORT_TABS }).distinct()
            val src = when (sport) { null -> emptyList(); "Football" -> matches; else -> games.filter { it.group == sport } }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Box(Modifier.bleed(Gutter, GutterEnd)) { SectionTitle(t("Live Sports"), tf("{1} live now", (matches + games).count { it.live })) }
                    Box(Modifier.bleed(Gutter, GutterEnd)) {
                        LazyRow(Modifier.tvEdgeFade(), contentPadding = PaddingValues(start = Gutter, end = GutterEnd), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(groups, key = { it }) { g -> Chip(t(g), sport == g) { sport = g } }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            if (sport == null) items(groups, key = { "g$it" }) { g ->
                val l = if (g == "Football") matches else games.filter { it.group == g }
                SportTile(g, l, Modifier.fillMaxWidth().then(if (g == groups.first()) Modifier.focusRequester(firstMatch) else Modifier)) { sport = g }
            }
            val q = query.trim().lowercase()
            val shown = src.filter { q.isEmpty() || "${it.home} ${it.away} ${it.league}".lowercase().contains(q) }
            if (sport != null && shown.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Message("No matches right now", "Live games show here when they start.") }
            else items(shown, key = { "m" + it.id }) { m -> MatchCard(m, Modifier.fillMaxWidth().then(if (m == shown.first()) Modifier.focusRequester(firstMatch) else Modifier)) {
                if (m.live) choosing = m
                else android.widget.Toast.makeText(ctx, tf("Starts at {1}", m.time), android.widget.Toast.LENGTH_SHORT).show()
            } }
        } else if (l == null) items(8) { Box(Modifier.aspectRatio(16f / 10f).shimmer(RoundedCornerShape(16.dp))) }
        else {
            val q = query.trim().lowercase()
            val shown = l.filter { (cat.isEmpty() || it.cats.contains(cat) || (cat == "general" && it.cats.isEmpty())) && (q.isEmpty() || it.name.lowercase().contains(q)) }
            if (shown.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Message("No channels here", "Try another country or category.") }
            else items(shown.take(limit), key = { it.id }) { ch ->
                ChannelTile(ch, favs.any { it.id == ch.id }, { Live.play(ctx, shown, shown.indexOf(ch)) }) {
                    val on = Live.toggleFav(ctx, ch); favs = Live.favs(ctx)
                    android.widget.Toast.makeText(ctx, t(if (on) "Added to Favourites" else "Removed from Favourites"), android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            // Big lists (All has thousands) come in steps.
            if (shown.size > limit) item(span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                    GhostButton(tf("Show more ({1} left)", shown.size - limit), null) { limit += 120 }
                }
            }
        }
    }
    choosing?.let { m -> StreamPicker(m, { choosing = null }) { st ->
        choosing = null
        Live.play(ctx, listOf(Channel("m${m.id}", "${m.home} vs ${m.away}", m.homeLogo, st.url, listOf("sports"), st.referrer, st.referrer?.let { UA_LIVE })), 0)
    } }
    if (picking && idx != null) {
        androidx.compose.ui.window.Dialog({ picking = false }) {
            Column(Modifier.fillMaxWidth().heightIn(max = 560.dp).clip(RoundedCornerShape(22.dp)).background(Panel).padding(vertical = 14.dp)) {
                Text("Country", fontSize = 19.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, style = jakarta(), modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
                androidx.compose.foundation.lazy.LazyColumn {
                    items(idx.countries.sortedBy { it.second }, key = { it.first }) { (code, name, n) ->
                        Row(Modifier.fillMaxWidth().focusGlow(RoundedCornerShape(12.dp), grow = false).combinedClickable { cc = code; picking = false }.padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            NetImage(Live.flag(code), null, Modifier.size(24.dp, 17.dp).clip(RoundedCornerShape(3.dp)), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                            Spacer(Modifier.width(12.dp))
                            androidx.compose.material3.Text(name, color = if (code == cc) Violet else Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, style = jakarta(), modifier = Modifier.weight(1f))
                            androidx.compose.material3.Text("$n", color = Muted, fontSize = 13.sp, style = jakarta())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberSaveableString(key: String, default: String): MutableState<String> {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val p = remember { ctx.getSharedPreferences("movio_live", Context.MODE_PRIVATE) }
    val s = remember { mutableStateOf(p.getString(key, null) ?: default) }
    LaunchedEffect(s.value) { p.edit().putString(key, s.value).apply() }
    return s
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChannelTile(ch: Channel, fav: Boolean, onOpen: () -> Unit, onFav: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    var f by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 11f).onFocusChanged { f = it.hasFocus }.lift(f, shape).clip(shape)
                .background(Brush.radialGradient(listOf(Color(0xFF2A2B3A), Color(0xFF15161F)), radius = 600f))
                .border(1.dp, Color.White.copy(alpha = .07f), shape)
                .combinedClickable(onLongClick = onFav, onClick = onOpen),
            contentAlignment = Alignment.Center,
        ) {
            if (ch.logo != null) NetImage(ch.logo, null, Modifier.fillMaxWidth(.7f).fillMaxHeight(.62f))
            else androidx.compose.material3.Text(ch.name.take(2).uppercase(), fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = Soft, style = jakarta())
            LiveBadge(Modifier.align(Alignment.TopStart).padding(6.dp), small = true)
            if (fav) androidx.compose.material3.Text("★", color = Color(0xFFFFD25E), fontSize = 15.sp, modifier = Modifier.align(Alignment.TopEnd).padding(horizontal = 9.dp, vertical = 5.dp))
        }
        androidx.compose.material3.Text(ch.name, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = Color.White, style = jakarta(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text((ch.cats.firstOrNull() ?: "general").replaceFirstChar { it.uppercase() }, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Muted, style = jakarta())
    }
}

@Composable
fun LiveBadge(modifier: Modifier = Modifier, small: Boolean = false) {
    Row(modifier.clip(RoundedCornerShape(5.dp)).background(Color(0xE6FF3B5C)).padding(horizontal = if (small) 5.dp else 7.dp, vertical = if (small) 2.dp else 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(if (small) 4.dp else 5.dp).clip(RoundedCornerShape(50)).background(Color.White))
        Spacer(Modifier.width(if (small) 4.dp else 5.dp))
        androidx.compose.material3.Text("LIVE", fontSize = if (small) 8.5.sp else 10.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, letterSpacing = .6.sp)
    }
}

/** Full-screen live channel; ↑ ↓ (or Channel +/−) change channel on a remote. */
class LivePlayerActivity : ComponentActivity() {
    private lateinit var exo: ExoPlayer
    private lateinit var view: PlayerView
    private var i by mutableIntStateOf(0)
    private var state by mutableStateOf("tuning") // tuning · playing · off
    private var controls by mutableStateOf(true)
    private var fav by mutableStateOf(false)
    private var token = 0
    private var lastTouch = 0L
    private var tv = false
    private val list get() = Live.queue

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // "test_urls": play these streams as channels (the emulator screenshot test uses it).
        intent.getStringArrayExtra("test_urls")?.let { u -> Live.queue = u.mapIndexed { n, x -> Channel("t$n", "Test channel ${n + 1}", null, x, emptyList(), null, null) } }
        if (list.isEmpty()) { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        i = intent.getIntExtra("i", 0).coerceIn(0, list.lastIndex)
        // Live: keep a 20–60s cushion and wait for 8s after a stall, so a slow patch doesn't play-stop-play every few seconds.
        // Decoder fallback: if the TV's main video decoder chokes on a stream, use its next one instead of stuttering.
        exo = ExoPlayer.Builder(this, androidx.media3.exoplayer.DefaultRenderersFactory(this).setEnableDecoderFallback(true)).setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(20_000, 60_000, 2_500, 8_000).build()).build()
        view = PlayerView(this).apply { useController = false; player = exo; setBackgroundColor(android.graphics.Color.BLACK); keepScreenOn = true }
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(s: Int) { if (s == Player.STATE_READY) { state = "playing"; played = true } }
            override fun onPlayerError(error: PlaybackException) {
                // Once a channel has played, a network hiccup isn't "off air": keep trying the same stream quietly.
                if (!played) return failed()
                val t = token
                lifecycleScope.launch {
                    delay(1500)
                    if (t != token) return@launch
                    if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) exo.seekToDefaultPosition()
                    exo.prepare(); exo.playWhenReady = true
                }
            }
        })
        val root = FrameLayout(this)
        val overlay = ComposeView(this)
        root.addView(view, FrameLayout.LayoutParams(-1, -1))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        val tvDevice = packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
        tv = tvDevice
        overlay.setContent { CompositionLocalProvider(LocalTv provides tvDevice) { Overlay() } }
        tune()
        lifecycleScope.launch { while (true) { delay(1000); if (controls && state == "playing" && System.currentTimeMillis() - lastTouch > 4000) controls = false } }
        // Admin page: which channel is on (every 4 minutes while it plays).
        lifecycleScope.launch { while (true) { delay(20_000); if (state == "playing") { Ping.watching(this@LivePlayerActivity, list[i].name, "live"); delay(220_000) } } }
    }

    private var viaHelper = false
    private var played = false
    private fun tune(helper: Boolean = false) {
        val ch = list[i]
        val t = ++token
        viaHelper = helper
        played = false
        state = "tuning"; fav = Live.isFav(this, ch); poke()
        exo.stop()
        lifecycleScope.launch {
            val url = if (ch.url.startsWith("football:")) withContext(Dispatchers.IO) {
                runCatching {
                    val c = URL("$HELPER/football/stream/${ch.url.removePrefix("football:")}").openConnection() as HttpURLConnection
                    c.connectTimeout = 8000; c.readTimeout = 10000
                    JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optString("url").ifBlank { null }
                }.getOrNull()
            } else if (!helper) ch.url else if (ch.referrer?.contains("strmfree") == true) withContext(Dispatchers.IO) {
                // strmfree straight from the phone didn't play (some networks): the same match through Movio's Supabase function and helper.
                runCatching {
                    val c = URL("$SF?embed=${java.net.URLEncoder.encode(ch.referrer, "UTF-8")}").openConnection() as HttpURLConnection
                    c.connectTimeout = 10000; c.readTimeout = 40000
                    // The same quality that was picked (it used to always take the first one, which could be the one that failed).
                    val want = Regex("/live[^/]*/[^/]*?(\\d{3,4}p)[^/]*/index").find(ch.url)?.groupValues?.get(1)?.let { if (it == "2160p") "4K" else it }
                    val a = org.json.JSONArray(c.inputStream.bufferedReader().use { it.readText() })
                    val all = (0 until a.length()).map { a.getJSONObject(it) }
                    (all.firstOrNull { it.optString("label") == want } ?: all.first()).getString("url") + "&seg=1"
                }.getOrNull()
            } else withContext(Dispatchers.IO) {
                runCatching {
                    val enc = { s: String? -> java.net.URLEncoder.encode(s ?: "", "UTF-8") }
                    val c = URL("$HELPER/live?u=${enc(ch.url)}&r=${enc(ch.referrer)}&a=${enc(ch.ua)}").openConnection() as HttpURLConnection
                    c.connectTimeout = 8000; c.readTimeout = 10000
                    JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optString("url").ifBlank { null }
                }.getOrNull()
            }
            if (t != token) return@launch
            if (url == null) { state = "off"; return@launch }
            val headers = HashMap<String, String>()
            if (!helper) { ch.referrer?.let { headers["Referer"] = it; headers["Origin"] = runCatching { URL(it).let { u -> "${u.protocol}://${u.host}" } }.getOrDefault(it) } }
            val ds = DefaultHttpDataSource.Factory().setUserAgent(if (!helper) ch.ua ?: UA_LIVE else UA_LIVE).setDefaultRequestProperties(headers)
                .setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(10_000).setReadTimeoutMs(15_000)
            exo.setMediaSource(HlsMediaSource.Factory(UnwrapDataSource.Factory(ds))
                // Ride out short network drops (a live chunk gets several tries before it counts as an error).
                .setLoadErrorHandlingPolicy(androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(8)).createMediaSource(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8)
                    // No fixed 20s offset: many match streams keep only ~12s, and sitting past their start made the player
                    // fall out of the stream and jump back in (the lag-and-skip on TVs). The stream's own offset fits it.
                    .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f).build()).build()))
            exo.prepare(); exo.playWhenReady = true
            delay(20_000)
            if (t == token && state == "tuning") failed()
        }
    }

    private fun failed() {
        // Straight from the channel didn't work: try once through Movio's helper, then say it's off air.
        if (!viaHelper) tune(helper = true) else { state = "off"; controls = true }
    }

    private fun step(d: Int) { i = (i + d + list.size) % list.size; tune() }
    private fun poke() { lastTouch = System.currentTimeMillis(); controls = true }

    /** 10s back or forward inside what the stream keeps; forward never passes live. */
    private fun seekBy(ms: Long) {
        val dur = exo.duration
        if (dur == androidx.media3.common.C.TIME_UNSET || dur <= 0) return
        // Many match streams keep only ~12s, so steps stay inside it: back to its start, forward up to a second before live.
        exo.seekTo((exo.currentPosition + ms).coerceIn(0, (dur - 1_000).coerceAtLeast(0)))
    }

    // TV remote, like the film player: the channel (CH) buttons change channel; the arrows and OK show the bar, and
    // left/right seek. Read before the on-screen buttons see the arrows, so focus never steals them.
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (!tv) return super.dispatchKeyEvent(e)
        val down = e.action == KeyEvent.ACTION_DOWN
        when (e.keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP -> { if (down) step(-1); return true }
            KeyEvent.KEYCODE_CHANNEL_DOWN -> { if (down) step(1); return true }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> { if (down) { seekBy(-10_000); poke() }; return true }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { if (down) { seekBy(10_000); poke() }; return true }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) poke(); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (down && e.repeatCount == 0) { if (controls) exo.playWhenReady = !exo.playWhenReady; poke() }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { if (down) { exo.playWhenReady = !exo.playWhenReady; poke() }; return true }
        }
        return super.dispatchKeyEvent(e)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP -> { step(-1); return true }
            KeyEvent.KEYCODE_CHANNEL_DOWN -> { step(1); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { exo.playWhenReady = !exo.playWhenReady; poke(); return true }
        }
        poke()
        return super.onKeyDown(keyCode, event)
    }

    override fun onStop() { super.onStop(); if (::exo.isInitialized) exo.pause() }
    override fun onStart() { super.onStart(); if (::exo.isInitialized && state == "playing") exo.play() }
    override fun onDestroy() { if (isFinishing) Ping.stopped(this); super.onDestroy(); if (::exo.isInitialized) exo.release() }

    @Composable
    private fun Overlay() {
        val ch = list[i]
        Box(Modifier.fillMaxSize().combinedClickableNoRipple { if (controls) controls = false else poke() }) {
            if (state == "tuning") Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Violet)
                Spacer(Modifier.height(12.dp))
                Text("Tuning in…", color = Soft, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, style = jakarta())
            }
            if (state == "off") Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("This channel is off air right now", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, style = jakarta())
                Spacer(Modifier.height(14.dp))
                PrimaryButton("Next channel", R.drawable.ic_next) { step(1) }
            }
            AnimatedVisibility(controls, Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) {
                Box(Modifier.fillMaxSize()) {
                    Row(
                        Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .75f), Color.Transparent)))
                            .windowInsetsPadding(WindowInsets.displayCutout).padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GlassIcon(R.drawable.ic_back) { finish() }
                        Spacer(Modifier.width(14.dp))
                        if (ch.logo != null) { NetImage(ch.logo, null, Modifier.size(56.dp, 38.dp)); Spacer(Modifier.width(12.dp)) }
                        Column(Modifier.weight(1f)) {
                            androidx.compose.material3.Text(ch.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, style = jakarta(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(4.dp))
                            LiveBadge()
                        }
                        androidx.compose.material3.Text(if (fav) "★" else "☆", color = if (fav) Color(0xFFFFD25E) else Color.White, fontSize = 26.sp,
                            modifier = Modifier.clip(RoundedCornerShape(50)).focusGlow(RoundedCornerShape(50)).clickableNoRipple { fav = Live.toggleFav(this@LivePlayerActivity, ch) }.padding(10.dp))
                    }
                    Row(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .75f))))
                            .padding(horizontal = 20.dp, vertical = 22.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (tv) SeekBar() else {
                            GhostButton("Previous", R.drawable.ic_back) { step(-1) }
                            GlassIcon(if (exo.playWhenReady) R.drawable.ic_pause else R.drawable.ic_play_fill, size = 54.dp) { exo.playWhenReady = !exo.playWhenReady; poke() }
                            GhostButton("Next", R.drawable.ic_next) { step(1) }
                        }
                    }
                }
            }
        }
    }

    /** TV: play state, the stream's rewind window with where you are in it, and "LIVE" or how far behind it you are. */
    @Composable
    private fun RowScope.SeekBar() {
        var pos by remember { mutableLongStateOf(0L) }
        var dur by remember { mutableLongStateOf(0L) }
        var playing by remember { mutableStateOf(true) }
        LaunchedEffect(Unit) { while (true) { pos = exo.currentPosition; dur = exo.duration.coerceAtLeast(0); playing = exo.playWhenReady; delay(250) } }
        val behind = (dur - pos).coerceAtLeast(0)
        val live = dur <= 0 || behind < 5_000
        Icon(painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play_fill), null, tint = Color.White, modifier = Modifier.size(30.dp))
        Box(Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = .25f))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 1f).background(Violet))
        }
        androidx.compose.material3.Text(
            if (live) "LIVE" else "−%d:%02d".format(behind / 60_000, behind / 1000 % 60),
            color = if (live) Color(0xFFFF5A5F) else Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, style = jakarta(),
            modifier = Modifier.widthIn(min = 64.dp),
        )
    }
}

const val SF = "https://wnhrkkgsedcaidvwzwfq.supabase.co/functions/v1/sf"
const val UA_LIVE = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

private fun Modifier.combinedClickableNoRipple(onClick: () -> Unit) = this.then(Modifier.clickableNoRipple(onClick))
