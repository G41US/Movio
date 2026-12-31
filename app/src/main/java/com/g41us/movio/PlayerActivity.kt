package com.g41us.movio

import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.key
import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Rational
import android.view.KeyEvent
import android.view.MotionEvent
import android.media.AudioManager
import android.widget.Toast
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.focusRequester
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import androidx.core.content.res.ResourcesCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream

/**
 * Plays a title in Movio's own player from one of many sources. Movio's direct source asks the
 * stream service by TMDB id; any other source's page loads out of sight and the stream its player
 * requests is caught and played natively, so the source's player and its ads never show. If a
 * source can't be caught, Movio moves to the next one, and finally shows the source's page.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    companion object {
        /** Sources whose video servers only answer the site's own player: it plays on the page, under Movio's controls. */
        val PAGE_PLAYED = setOf("Prime", "Swift", "VIP")
        fun startNollywood(context: Context, videoId: String) {
            context.startActivity(Intent(context, PlayerActivity::class.java).putExtra("nollywoodVideo", videoId))
        }

        /** [party]: a watch party's code (the player follows everyone in it); [host] if you started it. */
        fun start(context: Context, t: Title, season: Int, episode: Int, offline: String? = null, party: String? = null, host: Boolean = false) {
            Store.get(context).watched(t, season, episode)
            context.startActivity(
                Intent(context, PlayerActivity::class.java)
                    .putExtra("id", t.id).putExtra("kind", t.kind.name).putExtra("name", t.name)
                    .putExtra("s", season).putExtra("e", episode).putExtra("offline", offline)
                    .putExtra("party", party).putExtra("host", host)
                    .putExtra("art", t.backdrop ?: t.poster).putExtra("year", t.year)
            )
        }
    }

    private enum class Phase { FINDING, NATIVE, WEB, FAILED }

    private data class Stream(val url: String, val headers: Map<String, String>, val hls: Boolean)

    private lateinit var webView: WebView
    private lateinit var playerView: PlayerView
    private lateinit var fullscreen: FrameLayout
    private lateinit var exo: ExoPlayer
    private var customView: View? = null
    private val main = Handler(Looper.getMainLooper())
    private val feelJs by lazy { assets.open("feel.js").bufferedReader().use { it.readText() } }
    private val sniffJs by lazy { assets.open("sniff.js").bufferedReader().use { it.readText() } }
    private val playerJs by lazy { assets.open("player.js").bufferedReader().use { it.readText() } }
    private val store by lazy { Store.get(this) }
    private val prefs by lazy { getSharedPreferences("movio_player", MODE_PRIVATE) }

    private var phase by mutableStateOf(Phase.FINDING)
    /** The film playing on the source's own page (see [PAGE_PLAYED]), driven by Movio's controls. */
    private var pagePlayer by mutableStateOf<PagePlayer?>(null)
    /** Whichever is playing the film: Movio's own player or the page's. */
    private val active: Player get() = pagePlayer ?: exo
    private var label by mutableStateOf("")
    private var fill by mutableStateOf(false)
    private var webBar by mutableStateOf(true)
    private var pip by mutableStateOf(false)
    private var sourcesOpen by mutableStateOf(false)
    private val tvDevice by lazy {
        packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK) ||
            getSystemService(android.app.UiModeManager::class.java)?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
    }
    private var sourceIndex by mutableIntStateOf(0)
    private var status by mutableStateOf("Loading")
    private val failedSources = mutableSetOf<Int>()
    private var controlsVisible by mutableStateOf(true)
    private var episodesList by mutableStateOf<List<Episode>>(emptyList())
    private var episodeCount = 0
    private var seasonCount = 0
    private var aspect by mutableIntStateOf(0)
    private var subSizeState by mutableIntStateOf(1)
    private var subStyleState by mutableIntStateOf(1)
    private var subColorState by mutableIntStateOf(0)
    private var art: String? = null
    private var subOffsetState by mutableLongStateOf(0L)
    private var downloadLabelState by mutableStateOf<String?>(null)
    private var offlineId: String? = null
    private var resumedAt by mutableLongStateOf(0L)
    private var segments by mutableStateOf<List<Segment>>(emptyList())
    private var segmentsFor = ""

    private var id = 0
    private var kind = Kind.MOVIE
    private var name = ""
    private var season = 1
    private var episode = 1
    private var title: Title? = null
    /** Expected length from TMDB, to spot a source playing the wrong title. */
    @Volatile private var runtimeMs = 0L

    // Per-attempt state.
    private val candidates = mutableListOf<Stream>()
    private val rejected = mutableSetOf<String>()
    private var trying: Stream? = null
    private var attempt = 0
    private var auto = true
    private var autoTried = 0
    private var resolveJob: Job? = null
    private var subtitleTracks: List<Subtitle> = emptyList()
    private var subtitleJob: Job? = null
    private val pageSubs = linkedSetOf<String>()
    @Volatile private var pageHost = ""

    private val source get() = Sources.all[sourceIndex]
    /** The expected length of what's playing now (each episode has its own), to spot a source playing the wrong title. */
    private fun loadRuntime() {
        runtimeMs = 0L
        val s0 = season; val e0 = episode
        lifecycleScope.launch {
            val r = try {
                val t = title ?: Title(id, kind, name, "", null, null, null, 0.0)
                if (kind == Kind.MOVIE) (Tmdb.details(t).runtime ?: 0) * 60_000L
                else (Tmdb.episodes(id, s0).firstOrNull { it.number == e0 }?.runtime ?: 0) * 60_000L
            } catch (_: Exception) { 0L }
            if (s0 == season && e0 == episode) runtimeMs = r
        }
    }
    /** Next episode starts on the source that's playing this one (it has the show), else the usual first. */
    private val keepSource get() = party?.st?.src?.takeIf { it.isNotBlank() } ?: source.name.takeIf { it in Source.HELPED && sourceIndex !in failedSources } ?: firstSource
    private val firstSource get() = intent.getStringExtra("source") ?: Sources.lead(kind, year, isAnime)
    private val year get() = title?.year ?: intent.getStringExtra("year")

    /** Anime (per Movio's helper): starts on Wave, AnimeWave's source. */
    private var isAnime = false
    /** AniList id and episode for [season]/[episode] from Movio's helper, or null when it isn't anime. */
    private suspend fun animeRef(s: Int, e: Int): Pair<Int, Int>? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            val c = java.net.URL("$HELPER/animemap/${if (kind == Kind.MOVIE) "movie" else "tv"}/$id/$s/$e").openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 4000; c.readTimeout = 4000
            val o = org.json.JSONObject(c.inputStream.bufferedReader().readText())
            if (o.optBoolean("anime")) o.getInt("anilist") to o.getInt("ep") else null
        } catch (_: Exception) { null }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    // Embedded films use a separate WebView without the general source bridge.
    private var filmPlayer: NollywoodPlayer? = null

    override fun onResume() {
        super.onResume()
        filmPlayer?.onResume()
    }

    override fun onPause() {
        filmPlayer?.onPause()
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        I18n.init(this)
        super.onCreate(savedInstanceState)
        intent.getStringExtra("nollywoodVideo")?.let { videoId ->
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            immersive()
            val player = NollywoodPlayer(this, videoId)
            filmPlayer = player
            player.open()
            return
        }
        AdBlock.warm(this)
        // Admin page: what's playing (every 4 minutes while it plays).
        lifecycleScope.launch {
            while (true) {
                kotlinx.coroutines.delay(20_000)
                if (::exo.isInitialized && exo.isPlaying) {
                    val n = title?.name ?: intent.getStringExtra("name") ?: ""
                    Ping.watching(this@PlayerActivity, if (kind == Kind.TV) "$n · S$season E$episode" else n, if (kind == Kind.TV) "tv" else "movie")
                    kotlinx.coroutines.delay(220_000)
                }
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        immersive()

        id = intent.getIntExtra("id", 0)
        kind = Kind.valueOf(intent.getStringExtra("kind") ?: "MOVIE")
        name = intent.getStringExtra("name").orEmpty()
        season = intent.getIntExtra("s", 1)
        episode = intent.getIntExtra("e", 1)
        title = store.continueWatching.firstOrNull { it.title.id == id && it.title.kind == kind }?.title
        updateLabel()
        offlineId = intent.getStringExtra("offline")
        subSizeState = store.subSize; subStyleState = store.subStyle; subColorState = store.subColor; art = intent.getStringExtra("art")
        if (kind == Kind.TV) lifecycleScope.launch { loadEpisodeInfo() }
        if (!intent.getBooleanExtra("demo", false)) loadRuntime()

        plan = PlaybackSettings.cached(this)
        cap = prefs.getInt("maxVideoHeight", 0)
        exo = createPlayer()
        applyLowData()

        intent.getStringExtra("party")?.takeIf { it.length == 4 }?.let { startParty(it, intent.getBooleanExtra("host", false)) }
        // Movio's player shares the page's cookies, both ways, like the page's own player would.
        if (java.net.CookieHandler.getDefault() !is WebCookies) java.net.CookieHandler.setDefault(WebCookies())
        Net.prepare(this)
        val root = FrameLayout(this).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        webView = WebView(this)
        playerView = PlayerView(this).apply {
            useController = false
            player = exo
            setShutterBackgroundColor(android.graphics.Color.BLACK)
            // Bars around the picture are always black, never whatever sits behind the player.
            setBackgroundColor(android.graphics.Color.BLACK)
            setKeepContentOnPlayerReset(true)
            visibility = View.GONE
        }
        // Registered after PlayerView's own listener, so this filtered set is what shows:
        // drops lines that are ads baked into subtitle files ("Visit xyz.ru to watch…").
        attachPlayer(exo)
        lifecycleScope.launch { while (true) { kotlinx.coroutines.delay(100); speech.clock = active.currentPosition; renderOwnSubs() } }
        nightOn = prefs.getBoolean("night", false); applyNight()
        // A stream that stops loading without an error: after 20 s stuck, recover like a failure.
        lifecycleScope.launch {
            var stuck = 0; var smooth = 0
            while (true) {
                kotlinx.coroutines.delay(1_000)
                val waiting = phase == Phase.NATIVE && exo.playWhenReady && exo.playbackState == Player.STATE_BUFFERING
                stuck = if (waiting) stuck + 1 else 0
                smooth = if (exo.isPlaying) smooth + 1 else 0
                if (smooth >= 60) reconnects = 0
                if (stuck >= 20) { stuck = 0; onStreamFailed() }
            }
        }
        lifecycleScope.launch {
            var rounds = 0
            while (true) {
                // Often at first (quick fix), then once a minute to catch slow drift.
                kotlinx.coroutines.delay(if (rounds < 20) 15_000 else 60_000)
                if (phase != Phase.NATIVE || !exo.isPlaying) continue
                rounds++
                syncSubtitles()
            }
        }
        applySubtitleStyle()
        fullscreen =FrameLayout(this).apply { visibility = View.GONE; setBackgroundColor(android.graphics.Color.BLACK) }
        val overlay = ComposeView(this)
        root.addView(webView, FrameLayout.LayoutParams(-1, -1))
        root.addView(playerView, FrameLayout.LayoutParams(-1, -1))
        root.addView(overSubs, FrameLayout.LayoutParams(-1, -1))
        root.addView(fullscreen, FrameLayout.LayoutParams(-1, -1))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        overlay.setContent {
            val base = androidx.compose.ui.platform.LocalDensity.current
            val density = if (tvDevice) androidx.compose.ui.unit.Density(base.density * 1.15f, base.fontScale) else base
            androidx.compose.runtime.CompositionLocalProvider(LocalTv provides tvDevice, androidx.compose.ui.platform.LocalDensity provides density) { Overlay() }
        }

        setupWebView()
        val off = offlineId
        if (intent.getBooleanExtra("demo", false)) { demo = true; phase = Phase.NATIVE; playerView.visibility = View.VISIBLE } else
        if (off != null) playOffline(off) else {
            // Give a fresh source order a short head start. A slow refresh can still help retries.
            if (!intent.getBooleanExtra("demo_slow", false)) lifecycleScope.launch {
                val generation = attempt
                val refresh = launch { plan = PlaybackSettings.refresh(applicationContext) }
                isAnime = animeRef(season, episode) != null
                kotlinx.coroutines.withTimeoutOrNull(250L) { refresh.join() }
                if (generation == attempt) startAutomatic()
            }
        }
        lifecycleScope.launch { while (true) { refreshDownloadLabel(); prepareNext(); pagePlayer?.setSubs(allSubs, I18n.subLang); kotlinx.coroutines.delay(2000) } }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    sourcesOpen -> sourcesOpen = false
                    customView != null -> webView.webChromeClient?.onHideCustomView()
                    else -> finish()
                }
            }
        })
    }

    // ---------- UI ----------

    @Composable
    private fun Overlay() {
        if (pip) return
        Box(Modifier.fillMaxSize()) {
            when (phase) {
                Phase.NATIVE -> {
                    @Suppress("UNUSED_VARIABLE") val rev = partyRev
                    val blocking = party?.let { p -> (partyHost && !partyStarted) || (p.others.any { it.waiting } && (p.st?.playing == true || p.st?.held == true)) } == true
                    // (TV: while the source list is open the controls step aside, so the remote stays in the list.)
                    if (!blocking && !(tvDevice && sourcesOpen)) androidx.compose.runtime.key(playerRevision) { PlayerControls(exo, host, controlsVisible) { controlsVisible = it; placeSubtitles() } }
                    switching?.let { target ->
                        Text("Checking $target…  Cancel", color = Color.White,
                            modifier = Modifier.align(Alignment.TopCenter).padding(16.dp)
                                .background(Color.Black.copy(alpha = .8f), RoundedCornerShape(10.dp))
                                .clickable { cancelStandby() }.padding(10.dp))
                    }
                    party?.let { PartyLayer(it) }
                    if (resumedAt > 0) Row(
                        Modifier.align(Alignment.BottomStart).safeDrawingPadding().padding(start = 24.dp, bottom = if (controlsVisible) 112.dp else 28.dp)
                            .clip(RoundedCornerShape(12.dp)).background(Color(0xF00E1017)).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Resumed at ${clock(resumedAt)}", color = Soft, fontSize = 13.sp, style = jakarta())
                        Spacer(Modifier.width(10.dp))
                        Text("Start over", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, style = jakarta(),
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color.White).playerGlow(RoundedCornerShape(8.dp)).clickable { exo.seekTo(0); resumedAt = 0L; store.savePosition(posKey(), 0, exo.duration.coerceAtLeast(1)) }
                                .padding(horizontal = 12.dp, vertical = 7.dp))
                    }
                }
                Phase.WEB -> pagePlayer?.let { pp -> if (!(tvDevice && sourcesOpen)) PlayerControls(pp, host, controlsVisible) { controlsVisible = it; placeSubtitles() } } ?: AnimatedVisibility(webBar, enter = fadeIn(), exit = fadeOut()) {
                    Row(
                        Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .75f), Color.Transparent)))
                            .safeDrawingPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GlassIcon(R.drawable.ic_back, size = 42.dp) { finish() }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(label, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, style = jakarta(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${source.name} · web player", color = Muted, fontSize = 12.sp, style = jakarta())
                        }
                        if (kind == Kind.TV) { GhostButton("Next", R.drawable.ic_next) { nextEpisode() }; Spacer(Modifier.width(10.dp)) }
                        GhostButton("Sources", R.drawable.ic_servers) { sourcesOpen = true }
                    }
                }
                Phase.FINDING, Phase.FAILED -> Box(Modifier.fillMaxSize().background(Ink).clipToBounds()) {
                    if (art != null) NetImage(Tmdb.img(art, "w1280"), null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().kenBurns())
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Ink.copy(alpha = .55f), .5f to Ink.copy(alpha = .7f), 1f to Ink)))
                Column(
                    Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    if (phase == Phase.FAILED) {
                        Message("Can't play right now", "None of the sources could play this. Check your connection or pick a source.", "Try again") {
                            failedSources.clear(); autoTried = 0; startAutomatic()
                        }
                    } else {
                        Text(label, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, style = jakarta(),
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 40.dp))
                        Spacer(Modifier.height(18.dp))
                        LoadingBar()
                        Spacer(Modifier.height(12.dp))
                        Text(status, color = Soft, fontSize = 13.sp, style = jakarta())
                        // Never just spin: after 20 s, offer the source list.
                        var slow by remember { mutableStateOf(false) }
                        val sourceButtonFocus = remember { androidx.compose.ui.focus.FocusRequester() }
                        LaunchedEffect(Unit) { kotlinx.coroutines.delay(if (intent.getBooleanExtra("demo_slow", false)) 3_000 else 20_000); slow = true }
                        val hostView = androidx.compose.ui.platform.LocalView.current
                        LaunchedEffect(slow) {
                            if (slow && tvDevice) {
                                // The page Movio is searching may be holding the remote's focus: take it back to this
                                // screen first, or OK goes to the hidden page and the button does nothing.
                                webView.clearFocus()
                                repeat(8) {
                                    kotlinx.coroutines.delay(150)
                                    hostView.requestFocus()
                                    if (runCatching { sourceButtonFocus.requestFocus() }.isSuccess && hostView.hasFocus()) return@LaunchedEffect
                                }
                            }
                        }
                        if (slow) {
                            Spacer(Modifier.height(22.dp))
                            Text("This is taking longer than usual", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, style = jakarta())
                            Spacer(Modifier.height(12.dp))
                            PrimaryButton("Pick a source", R.drawable.ic_servers, Modifier.focusRequester(sourceButtonFocus)) { sourcesOpen = true }
                        }
                    }
                }
                }
            }
            if (phase == Phase.FINDING || phase == Phase.FAILED) {
                Row(Modifier.fillMaxWidth().safeDrawingPadding().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    GlassIcon(R.drawable.ic_back, size = 42.dp) { finish() }
                    Spacer(Modifier.weight(1f))
                    GlassIcon(R.drawable.ic_servers, size = 42.dp) { sourcesOpen = true }
                }
            }
            AnimatedVisibility(
                sourcesOpen, modifier = Modifier.align(Alignment.CenterEnd),
                enter = slideInHorizontally { it } + fadeIn(), exit = slideOutHorizontally { it } + fadeOut(),
            ) { SourcesPanel() }
        }
    }

    @Composable
    private fun SourcesPanel() {
        Column(Modifier.fillMaxHeight().width(300.dp).background(Color(0xF2101219)).safeDrawingPadding().padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("Sources")
                Spacer(Modifier.weight(1f))
                GlassIcon(R.drawable.ic_close, size = 34.dp) { sourcesOpen = false }
            }
            Spacer(Modifier.height(4.dp))
            Text(if (phase == Phase.NATIVE && videoHeight > 0) "Playing at ${videoHeight}p · Quality limit" else "Native video quality limit", color = Muted, fontSize = 12.sp, style = jakarta())
            Row {
                listOf(0, 480, 720, 1080).forEach { height ->
                    Text(if (height == 0) "Auto" else "${height}p", color = if (cap == height) Color(0xFF5EE6A8) else Color.White,
                        fontSize = 13.sp, modifier = Modifier.playerGlow(RoundedCornerShape(8.dp), grow = false)
                            .clickable {
                                cap = height
                                prefs.edit().putInt("maxVideoHeight", height).apply()
                                applyLowData()
                            }.padding(8.dp))
                }
            }
            val mirrors = if (phase == Phase.NATIVE && party == null && offlineId == null)
                candidates.filter { it.url != trying?.url && it.url !in rejected } else emptyList()
            Spacer(Modifier.height(10.dp))
            // In the order Movio tries them, then any other sources you can pick.
            val shown = remember(sourceIndex, plan, season, episode) {
                val listed = Sources.order(kind, year, isAnime).map { Sources.index(it) } +
                    Sources.all.indices.filter { !Sources.all[it].hidden || it == sourceIndex }
                (order().filter { it in listed } + listed).distinct()
            }
            val at = shown.indexOf(sourceIndex).coerceAtLeast(0)
            val list = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = (at + mirrors.size - 2).coerceAtLeast(0))
            val pick = remember { androidx.compose.ui.focus.FocusRequester() }
            // Remote: start on the source that's playing now (a few tries: the list may still be sliding in).
            val hostView = androidx.compose.ui.platform.LocalView.current
            LaunchedEffect(Unit) { if (tvDevice) { webView.clearFocus(); repeat(8) { kotlinx.coroutines.delay(120); hostView.requestFocus(); if (runCatching { pick.requestFocus() }.isSuccess && hostView.hasFocus()) return@LaunchedEffect } } }
            LazyColumn(state = list) {
                itemsIndexed(mirrors) { k, stream ->
                    Text("${source.name} · Backup ${k + 1}", color = Color.White,
                        modifier = Modifier.fillMaxWidth().playerGlow(RoundedCornerShape(10.dp), grow = false)
                            .clickable { choose(sourceIndex, stream) }.padding(12.dp))
                }
                itemsIndexed(shown) { k, i -> run {
                    val s = Sources.all[i]
                    val selected = k == at
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp)
                            .then(if (selected) androidx.compose.ui.Modifier.focusRequester(pick) else androidx.compose.ui.Modifier)
                            .playerGlow(RoundedCornerShape(12.dp), grow = false).clip(RoundedCornerShape(12.dp))
                            .background(if (selected) Violet.copy(alpha = .28f) else Color.Transparent)
                            .border(1.dp, if (selected) Violet.copy(alpha = .6f) else Color.Transparent, RoundedCornerShape(12.dp))
                            .clickable { chooseSource(i) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(s.name, color = Color.White, fontSize = 15.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, style = jakarta())
                            when {
                                i in failedSources -> Text("Didn't play this title", color = Pink.copy(alpha = .8f), fontSize = 11.sp, style = jakarta())
                                s.name in plan.disabled -> Text("Manual only", color = Muted, fontSize = 11.sp)
                                s.web || s.name in PAGE_PLAYED -> Text("Web player", color = Muted, fontSize = 11.sp, style = jakarta())
                                else -> Text("Movio player", color = Color(0xFF5EE6A8), fontSize = 11.sp, style = jakarta())
                            }
                        }
                        if (selected) Icon(painterResource(R.drawable.ic_check), null, tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                } }
            }
        }
    }

    private fun updateLabel() { label = if (kind == Kind.TV) "$name · S$season E$episode" else name }
    private var resumeApplied = false
    private fun posKey() = title?.let { store.posKey(it, season, episode) } ?: "${kind.api}:$id${if (kind == Kind.TV) ":$season:$episode" else ""}"

    // ---------- Sources ----------

    private fun createPlayer(): ExoPlayer {
        // Our audio tap (for lining up subtitles) goes first in the audio chain.
        val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink? =
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf<androidx.media3.common.audio.AudioProcessor>(androidx.media3.exoplayer.audio.TeeAudioProcessor(speech)))
                    .build()
        }.setEnableDecoderFallback(true)
        // Start as soon as ~1 s is buffered instead of 2.5 s.
        val load = androidx.media3.exoplayer.DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 50_000, 1_000, 2_000).build()
        return ExoPlayer.Builder(this, renderers).setLoadControl(load).build()
    }

    private fun attachPlayer(owner: ExoPlayer) {
        owner.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) { if (owner !== exo) return; if (state == Player.STATE_READY) onReady(); partyBuffering(state) }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { partyMine(if (playWhenReady) "play" else "pause") }
                override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) { if (owner === exo) videoHeight = videoSize.height }
                override fun onPlayerError(error: PlaybackException) {
                    if (owner !== exo) return
                    if (phase != Phase.NATIVE) Ping.problem(this@PlayerActivity, source.name, name, if (viaChrome) "start (chrome engine)" else "start", trying?.url, error, SystemClock.uptimeMillis() - startedAt)
                    onStreamFailed()
                }
                override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) speech.seeked(new.positionMs)
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) { learnIntro(old.positionMs, new.positionMs); partyMine("seek") }
                }
                override fun onAudioSessionIdChanged(audioSessionId: Int) { applyNight() }
                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) { pickOwnSubtitle(tracks) }
            })
        owner.addListener(object : Player.Listener {
            override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
                // Movio draws external subtitles itself (so their timing can be fixed live); stream ones pass through.
                if (ownCues != null) { shownCues = null; renderOwnSubs() }
                else playerView.subtitleView?.setCues(cueGroup.cues.filterNot { c -> c.text?.let { SubAd.containsMatchIn(it) } == true })
            }
        })
    }

    private var standbyJob: Job? = null
    private var switching by mutableStateOf<String?>(null)
    private var playerRevision by mutableIntStateOf(0)
    private var videoHeight by mutableIntStateOf(0)
    private var cap by mutableIntStateOf(0)
    private var resumePoint: ResumePoint? = null
    private var plan by mutableStateOf(SourcePlan())

    private fun cancelStandby() {
        standbyJob?.cancel()
        standbyJob = null
        switching = null
    }

    internal fun chooseSource(index: Int) = choose(index, null)

    private fun choose(index: Int, mirror: Stream?) {
        sourcesOpen = false
        cancelStandby()
        if (phase == Phase.NATIVE && index == sourceIndex && mirror == null) return
        val target = Sources.all[index]
        val cached = if (mirror == null) savedLink(index) else null
        if (phase != Phase.NATIVE || party != null || offlineId != null ||
            (mirror == null && cached == null && target.name !in Source.HELPED)) {
            start(index, automatic = false)
            return
        }
        val generation = attempt
        val item = posKey()
        val begun = SystemClock.uptimeMillis()
        switching = target.name
        standbyJob = lifecycleScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val options = mutableListOf<Pair<Stream, List<Subtitle>>>()
                if (mirror != null) options.add(mirror to subtitleTracks)
                else if (cached != null) options.add(cached)
                // A stale saved link gets one fresh lookup while the original keeps playing.
                var lookup = mirror == null && target.name in Source.HELPED
                val seen = mutableSetOf<String>()
                while (options.isNotEmpty() || lookup) {
                    if (options.isEmpty()) {
                        lookup = false
                        val play = Source.takeWarm(target.name, kind, id, season, episode)
                            ?: Source.viaHelper(target.name, kind, id, season, episode) ?: break
                        for (choice in play.variants()) options.add(choice to play.subtitles)
                    }
                    val (stream, subs) = options.removeAt(0)
                    if (!seen.add(stream.url)) continue
                    val tracks = (subs + subtitleTracks).distinctBy { it.url }
                    val media = prepareMedia(stream, target, tracks, emptyList())
                    val standby = createPlayer()
                    var adopted = false
                    try {
                        standby.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().clearOverrides().build()
                        if (!standby.prepareReplacement(media.source, exo.currentPosition, runtimeMs)) continue
                        if (generation != attempt || phase != Phase.NATIVE || item != posKey() || party != null ||
                            isFinishing || isDestroyed || !matchesRuntime(standby.duration, runtimeMs)) return@launch
                        val previous = exo
                        val point = ResumePoint(item, previous.currentPosition, previous.playWhenReady)
                        savePosition()
                        attempt++
                        resolveJob?.cancel()
                        subtitleJob?.cancel()
                        if (index != sourceIndex) {
                            candidates.clear()
                            candidates.addAll(options.map { it.first })
                            rejected.clear()
                            pageSubs.clear()
                        }
                        if (candidates.none { it.url == stream.url }) candidates.add(stream)
                        rejected.remove(stream.url)
                        sourceIndex = index
                        trying = stream
                        fromCache = false
                        subtitleTracks = tracks
                        startedAt = begun
                        auto = false
                        autoTried = 0
                        phase = Phase.FINDING
                        resumePoint = point
                        exo = standby
                        adopted = true
                        playerView.player = standby
                        attachPlayer(standby)
                        playerRevision++
                        activateMedia(stream, media)
                        standby.syncReplacement(previous)
                        previous.release()
                        applyLowData()
                        applyNight()
                        videoHeight = standby.videoSize.height
                        pickOwnSubtitle(standby.currentTracks)
                        if (standby.playbackState == Player.STATE_READY) onReady()
                        return@launch
                    } finally {
                        if (!adopted) standby.release()
                    }
                }
                if (generation == attempt) {
                    if (mirror == null) {
                        failedSources.add(index)
                        PlaybackSettings.health.failure(target.name, item, SystemClock.elapsedRealtime())
                    } else rejected.add(mirror.url)
                    Toast.makeText(this@PlayerActivity, "Switch failed. Keeping the current video.", Toast.LENGTH_SHORT).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == attempt) Toast.makeText(this@PlayerActivity, "Could not prepare this source", Toast.LENGTH_SHORT).show()
                else throw e
            } finally {
                if (standbyJob == coroutineContext[Job]) switching = null
            }
        }
        standbyJob?.start()
    }

    private fun Playable.variants(): List<Stream> =
        (listOf(MediaOption(url, headers)) + alternatives).distinctBy { it.url }
            .map { Stream(it.url, it.headers, hls = !it.url.endsWith("#mp4") && !it.url.substringBefore('?').endsWith(".mp4", true)) }

    private fun playOptions(p: Playable) {
        val options = p.variants()
        candidates.addAll(options)
        trying = options.first()
        play(options.first())
    }

    private fun rememberSource() {
        if (offlineId == null && party == null && !demo)
            prefs.edit().putString("working:" + posKey(), source.name).apply()
    }

    private fun startAutomatic(preferred: String? = null, save: Boolean = true) {
        val explicit = party?.st?.src?.takeIf { it.isNotBlank() }
        val options = order()
        val next = explicit?.let { Sources.index(it) }
            ?: options.firstOrNull { Sources.all[it].name == preferred && preferred !in PlaybackSettings.health.cooling(SystemClock.elapsedRealtime()) }
            ?: options.firstOrNull()
        if (next == null) {
            cancelStandby()
            exo.stop()
            phase = Phase.FAILED
            return
        }
        start(next, automatic = true, save = save)
    }

    private fun start(index: Int, automatic: Boolean, save: Boolean = true, useCache: Boolean = true) {
        cancelStandby()
        if (!save && resumePoint?.key != posKey()) resumePoint = null
        if (save && party == null && offlineId == null && (phase == Phase.NATIVE || pagePlayer != null)) {
            resumePoint = ResumePoint(posKey(), active.currentPosition, active.playWhenReady)
        }
        videoHeight = 0
        recoveringBackup = false
        refusals = 0
        cacheAllowed = useCache
        // Only save when staying on the same episode (e.g. switching source); episode changes save before moving.
        if (save && (phase == Phase.NATIVE || pagePlayer != null)) savePosition()
        if (pagePlayer != null) {
            pagePlayer?.release(); pagePlayer = null
            ownCues = null; ownKey = null; shownCues = null
            overSubs.setCues(emptyList()); overSubs.visibility = View.GONE
        }
        resumedAt = 0L
        auto = automatic
        if (!automatic) { autoTried = 0; prefs.edit().putString("source2", Sources.all[index].name).apply() }
        // Picking a source by hand in a party moves everyone to it.
        party?.let { p -> if (!automatic) p.state(p.st?.playing ?: true, if (::exo.isInitialized) exo.currentPosition else 0, season, episode, "source", Sources.all[index].name) }
        sourceIndex = index
        startedAt = SystemClock.uptimeMillis()
        attempt++
        val segKey = "$season:$episode"
        if (segKey != segmentsFor) {
            segmentsFor = segKey; segments = emptyList(); segShift = 0L
            lifecycleScope.launch { val found = Segments.find(kind, id, season, episode); if (segmentsFor == segKey) segments = withLearned(found) }
        }
        val token = attempt
        candidates.clear(); rejected.clear(); trying = null; subtitleTracks = emptyList(); pageSubs.clear()
        resolveJob?.cancel()
        subtitleJob?.cancel()
        // Every source gets the full subtitle list (sources that bring their own keep theirs too).
        subtitleJob = lifecycleScope.launch {
            val found = Subtitles.find(kind, id, season, episode)
            if (token != attempt || found.isEmpty()) return@launch
            val want = I18n.subLang
            val hadMine = subtitleTracks.any { it.lang == want }
            subtitleTracks = (subtitleTracks + found).distinctBy { it.url }
            // Stream already playing without your language: reload in place so it shows up.
            if (phase == Phase.NATIVE && !hadMine && found.any { it.lang == want }) trying?.let { s -> val pos = exo.currentPosition; play(s); exo.seekTo(pos) }
        }
        exo.stop(); exo.clearMediaItems()
        playerView.visibility = View.GONE
        phase = Phase.FINDING
        status = if (autoTried > 0) "Finding the best stream" else "Loading"
        webView.stopLoading()
        // Played this before on this source? Its stream link usually still works: start straight away.
        if (offlineId == null && cacheAllowed) savedLink(index)?.let { (st, subs) ->
            fromCache = true
            if (subtitleTracks.isEmpty()) subtitleTracks = subs
            status = "Resuming"
            candidates.add(st)
            trying = st
            play(st)
            return
        }
        fromCache = false
        // Club, Mist and Main: Movio's helper hands over the stream itself, so it plays in Movio's
        // own player (never the source's web page with its ads). If it doesn't have the title, try the next source.
        if (source.name in Source.HELPED) {
            pageHost = ""
            webView.loadUrl("about:blank")
            (preloaded?.takeIf { it.first == "${source.name}:$season:$episode" && SystemClock.uptimeMillis() - it.third < 30 * 60_000 }?.second
                ?: Source.takeWarm(source.name, kind, id, season, episode))?.let { p ->
                preloaded = null
                subtitleTracks = (p.subtitles + subtitleTracks).distinctBy { it.url }
                status = "Next episode"
                playOptions(p)
                return
            }
            resolveJob = lifecycleScope.launch {
                val p = Source.viaHelper(source.name, kind, id, season, episode)
                if (token != attempt) return@launch
                if (p == null) { sourceFailed(); return@launch }
                subtitleTracks = (p.subtitles + subtitleTracks).distinctBy { it.url }
                playOptions(p)
            }
            return
        }
        if (source.direct) {
            pageHost = ""
            webView.loadUrl("about:blank")
            resolveJob = lifecycleScope.launch {
                try {
                    val p = Source.resolve(kind, id, season, episode)
                    if (token != attempt) return@launch
                    subtitleTracks = (p.subtitles + subtitleTracks).distinctBy { it.url }
                    playOptions(p)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (token == attempt) sourceFailed()
                }
            }
            return
        }

        if (source.name.startsWith("Wave")) {
            // AnimeWave's anime source goes by AniList id and its own episode count.
            val tk = token; val dub = source.name == "Wave Dub"
            lifecycleScope.launch {
                val ref = animeRef(season, episode)
                if (tk != attempt) return@launch
                if (ref == null) sourceFailed() else findOnPage("https://vidnest.fun/anime/${ref.first}/${ref.second}/${if (dub) "dub" else "sub"}", tk)
            }
            return
        }
        findOnPage(source.url(kind, id, season, episode), token)
    }

    /** Load [url] in the hidden page and catch its stream for Movio's player. */
    private fun findOnPage(url: String, token: Int) {
        pageHost = android.net.Uri.parse(url).host.orEmpty()
        webView.onResume()
        webView.visibility = View.VISIBLE; webView.isFocusable = false   // still searching: the remote stays on Movio's screen, not the hidden page
        // VIP is FlixMovie's player and expects to be opened from there; the rest are happy with any site.
        webView.loadUrl(url, mapOf("Referer" to Sources.referer(source.name)))
        // Web-tagged sources also get a native stream-sniff attempt first; sourceFailed() falls back to their page.
        // Many players wait for a tap on play; tap the middle for the viewer.
        // Players that open an ad window on the first press and only play on the next one get a few more presses and more time.
        val gated = source.name in setOf("Prime", "Swift", "VIP")
        (if (gated) listOf(2_500L, 5_000L, 8_000L, 11_000L, 14_000L, 18_000L, 22_000L) else listOf(2_500L, 5_000L, 8_000L))
            .forEach { d -> main.postDelayed({ if (token == attempt && phase == Phase.FINDING && trying == null) tapCentre() }, d) }
        main.postDelayed({ if (token == attempt && phase == Phase.FINDING && trying == null) { Ping.problem(this, source.name, name, "no stream found on the page", null); sourceFailed() } }, if (gated) 26_000 else 12_000)
        // However it's going, one source gets 35 s at most before the next one is tried.
        refusals = 0
        main.postDelayed({ if (token == attempt && phase == Phase.FINDING) { Ping.problem(this, source.name, name, "gave up after 35 s", trying?.url); trying = null; exo.stop(); sourceFailed() } }, 35_000)
    }

    /** This source couldn't play: try the next one, or show its page when it was picked by hand. */
    private fun sourceFailed() {
        failedSources.add(sourceIndex)
        if (offlineId == null && party == null) PlaybackSettings.health.failure(source.name, posKey(), SystemClock.elapsedRealtime())
        score(sourceIndex, 30_000)
        // A helper source that doesn't have this title: move on by itself, even if it's the one you picked.
        if (!auto && source.name in Source.HELPED) {
            Toast.makeText(this, tf("{1} doesn't have this one. Trying another source…", source.name), Toast.LENGTH_SHORT).show()
            auto = true; autoTried = 0
        }
        if (auto) {
            autoTried++
            val next = order().firstOrNull { it !in failedSources }
            if (next != null) { start(next, automatic = true); return }
        }
        if (source.direct || source.name in Source.HELPED) { phase = Phase.FAILED; return }
        showWeb(reload = false)
    }

    private var startedAt = 0L
    private var counted = false

    // ---------- Skip intro for shows nobody has timed ----------

    /** You skipped ahead early in an episode: remember it as this show's intro for the next episodes. */
    private fun learnIntro(from: Long, to: Long) {
        if (kind != Kind.TV || phase != Phase.NATIVE) return
        if (segments.any { it.type == "intro" }) return
        val jump = to - from
        if (from > 6 * 60_000 || jump !in 20_000..150_000) return
        // Keep the last three skips; one alone isn't trusted (cold opens differ from episode to episode).
        val seen = prefs.getString("intro2:$id", "").orEmpty().split("|").filter { it.isNotBlank() }
        prefs.edit().putString("intro2:$id", (seen + "${(from - 3_000).coerceAtLeast(0)},$to").takeLast(3).joinToString("|")).apply()
    }

    /**
     * Intro times are measured on the common web release, like subtitle files. When this stream turned out to
     * run ahead or behind that release (found by matching the subtitles to what's said), move the times the same way.
     */
    private var segShift = 0L
    private fun alignSegments(fit: SubAligner.Fit) {
        if (kotlin.math.abs(fit.scale - 1.0) > .002) return
        val shift = fit.offset.takeIf { kotlin.math.abs(it) in 1_500..90_000 } ?: 0L
        if (shift == segShift) return
        val d = shift - segShift; segShift = shift
        segments = segments.map { if (it.type == "learned") it else Segment(it.type, (it.startMs + d).coerceAtLeast(0), it.endMs?.plus(d)) }
    }

    private fun withLearned(found: List<Segment>): List<Segment> {
        if (kind != Kind.TV || found.any { it.type == "intro" }) return found
        // Only when you skipped at about the same place at least twice (start within 20 s, same length within 8 s).
        val seen = prefs.getString("intro2:$id", "").orEmpty().split("|").mapNotNull { e ->
            e.split(",").mapNotNull { it.toLongOrNull() }.takeIf { it.size == 2 }?.let { it[0] to it[1] }
        }
        val last = seen.lastOrNull() ?: return found
        val agree = seen.filter { kotlin.math.abs(it.first - last.first) < 20_000 && kotlin.math.abs((it.second - it.first) - (last.second - last.first)) < 8_000 }
        if (agree.size < 2) return found
        val a = agree.map { it.first }.sorted()[agree.size / 2]; val b = agree.map { it.second }.sorted()[agree.size / 2]
        return (found + Segment("learned", a, b)).sortedBy { it.startMs }
    }

    // ---------- Night mode: squeeze loud bits, lift quiet dialogue ----------

    private var nightOn by mutableStateOf(false)
    private var night: android.media.audiofx.DynamicsProcessing? = null

    private fun applyNight() {
        try { night?.release() } catch (_: Exception) {}
        night = null
        if (!nightOn || android.os.Build.VERSION.SDK_INT < 28) return
        val session = exo.audioSessionId.takeIf { it != C.AUDIO_SESSION_ID_UNSET && it != 0 } ?: return
        try {
            val cfg = android.media.audiofx.DynamicsProcessing.Config.Builder(
                android.media.audiofx.DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
                false, 0, true, 1, false, 0, true,
            ).build()
            val dp = android.media.audiofx.DynamicsProcessing(0, session, cfg)
            for (ch in 0 until 2) {
                val band = dp.getMbcBandByChannelIndex(ch, 0)
                band.isEnabled = true
                band.cutoffFrequency = 20_000f
                band.attackTime = 5f; band.releaseTime = 120f
                band.ratio = 4f; band.threshold = -30f; band.kneeWidth = 6f
                band.noiseGateThreshold = -90f; band.expanderRatio = 1f
                band.preGain = 0f; band.postGain = 12f
                dp.setMbcBandByChannelIndex(ch, 0, band)
                val lim = dp.getLimiterByChannelIndex(ch)
                lim.isEnabled = true; lim.threshold = -3f; lim.ratio = 10f; lim.attackTime = 1f; lim.releaseTime = 60f; lim.postGain = 0f
                dp.setLimiterByChannelIndex(ch, lim)
            }
            dp.setEnabled(true)
            night = dp
        } catch (_: Exception) {
            Toast.makeText(this, t("Night mode isn't supported on this device"), Toast.LENGTH_SHORT).show()
            nightOn = false
        }
    }
    private var fromCache = false
    private var cacheAllowed = true
    private var recoveringBackup = false
    private var reconnects = 0

    /** Stream links that worked, per episode/film and source, kept for 6 hours. */
    private val links by lazy { getSharedPreferences("movio_links", MODE_PRIVATE) }
    private fun linkKey(i: Int = sourceIndex) = "${posKey()}|${Sources.all[i].name}"

    private fun saveLink(st: Stream) {
        val o = org.json.JSONObject().put("url", st.url).put("hls", st.hls).put("t", System.currentTimeMillis())
            .put("h", org.json.JSONObject(st.headers as Map<*, *>))
            .put("subs", org.json.JSONArray().apply { subtitleTracks.forEach { put(org.json.JSONObject().put("l", it.label).put("g", it.lang).put("u", it.url).put("s", it.srt)) } })
        links.edit().putString(linkKey(), o.toString()).apply()
    }

    private fun dropLink() { links.edit().remove(linkKey()).apply() }

    private fun savedLink(i: Int): Pair<Stream, List<Subtitle>>? = try {
        links.getString(linkKey(i), null)?.let { org.json.JSONObject(it) }
            ?.takeIf { System.currentTimeMillis() - it.getLong("t") < 6 * 3_600_000L }
            ?.let { o ->
                val h = o.getJSONObject("h").let { j -> j.keys().asSequence().associateWith { j.getString(it) } }
                val subs = o.optJSONArray("subs")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { Subtitle(it.getString("l"), it.getString("g"), it.getString("u"), it.getBoolean("s")) } } ?: emptyList()
                Stream(o.getString("url"), h, o.getBoolean("hls")) to subs
            }
    } catch (_: Exception) { null }

    /** Average time each source takes to start (failures count as slow), so the quickest are tried first. */
    private fun score(i: Int, ms: Long) {
        val k = "speed:${Sources.all[i].name}"
        val old = prefs.getLong(k, -1L)
        prefs.edit().putLong(k, if (old < 0) ms else (old * 2 + ms) / 3).apply()
    }

    private fun fastest(): List<Int> = Sources.fallbackOrder.sortedBy { prefs.getLong("speed:${Sources.all[it].name}", 12_000L) }
    /** The sources that suit this title (servers 4 and 6 first for new films), then the backups. */
    private fun order(): List<Int> {
        val forced = intent.getStringExtra("source")?.takeIf { n -> Sources.all.any { it.name == n } }
        val defaults = (listOfNotNull(forced) + Sources.order(kind, year, isAnime) +
            listOf("Mist", "Azute", "Nero", "Flixify") + fastest().map { Sources.all[it].name })
            .filter { n -> Sources.all.any { it.name == n } }.distinct()
        val last = prefs.getString("working:" + posKey(), null) ?: title?.let { store.sourceFor(it) }
        return plan.order(defaults, last, failedSources.map { Sources.all[it].name }.toSet(),
            PlaybackSettings.health.cooling(SystemClock.elapsedRealtime()), forced).map { Sources.index(it) }
    }

    private fun tapCentre() {
        val x = webView.width / 2f; val y = webView.height / 2f
        val t = SystemClock.uptimeMillis()
        webView.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        webView.dispatchTouchEvent(MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, x, y, 0))
    }

    private fun showWeb(reload: Boolean) {
        cancelStandby()
        if (phase == Phase.NATIVE) savePosition()
        exo.pause()
        webView.evaluateJavascript("try{window.postMessage('movio-unmute','*')}catch(e){}", null)
        playerView.visibility = View.GONE
        if (reload) {
            if (source.direct) { start(Sources.fallbackOrder.first(), automatic = false); return }
            attempt++
            candidates.clear(); trying = null
            exo.stop()
            webView.onResume()
            webView.loadUrl(source.url(kind, id, season, episode), mapOf("Referer" to "https://braflix.at/"))
        }
        phase = Phase.WEB
        webView.visibility = View.VISIBLE; webView.isFocusable = true
        webBar = true
        main.postDelayed({ if (phase == Phase.WEB) webBar = false }, 5000)
    }

    /**
     * Prime, Swift and VIP: their video servers refuse every player but the site's own, so the film plays on
     * the page itself, blown up to fill the screen (nothing else of the site shows), under Movio's own controls.
     */
    private fun enterPage() {
        if (pagePlayer != null) return
        val pp = PagePlayer(mainLooper) { c -> webView.evaluateJavascript("try{window.postMessage('movio-cmd:$c','*')}catch(e){}", null) }
        pagePlayer = pp
        pp.addListener(object : Player.Listener {
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) { pickOwnSubtitle(tracks) }
        })
        pp.setSubs(allSubs, I18n.subLang)
        overSubs.visibility = View.VISIBLE
        phase = Phase.WEB
        webBar = false
        webView.evaluateJavascript("try{window.postMessage('movio-stage','*')}catch(e){}", null)
        playerView.visibility = View.GONE
        webView.visibility = View.VISIBLE; webView.isFocusable = true
        controlsVisible = true
        failedSources.remove(sourceIndex)
        rememberSource()
        PlaybackSettings.health.success(source.name)
        reconnects = 0
        val point = resumePoint?.takeIf { it.key == posKey() }
        resumePoint = null
        if (party == null && point != null) {
            pp.seekTo(point.position)
            pp.playWhenReady = point.playing
        } else if (party == null) store.position(posKey())?.let { (p, dur) -> if (p > 30_000 && (dur <= 0 || p < dur - 60_000)) pp.seekTo(p) }
    }

    private fun onCandidate(s: Stream) {
        if (source.name in PAGE_PLAYED) return
        if (s.url in rejected || candidates.any { it.url == s.url }) return
        candidates.add(s)
        // Movio's player takes it from here: the hidden page mustn't keep playing (and be heard) underneath.
        if (phase != Phase.WEB) webView.evaluateJavascript("try{window.postMessage('movio-mute','*')}catch(e){}", null)
        if (trying == null && phase != Phase.NATIVE) tryNext()
    }

    private fun tryNext() {
        val next = candidates.sortedByDescending { it.hls }.firstOrNull { it.url !in rejected } ?: run { trying = null; return }
        trying = next
        status = "Almost ready"
        val token = attempt
        lifecycleScope.launch {
            kotlinx.coroutines.withTimeoutOrNull(1_200) { subtitleJob?.join() }
            if (token == attempt && trying == next) play(next)
        }
        // Never stuck on "Almost ready": a stream that hasn't started in 15 s is dropped for the next one, or the next source.
        main.postDelayed({
            if (token == attempt && trying == next && phase != Phase.NATIVE && phase != Phase.WEB) {
                Ping.problem(this, source.name, name, "timeout state=${exo.playbackState} buffered=${exo.bufferedPosition}", next.url, exo.playerError, SystemClock.uptimeMillis() - startedAt)
                rejected.add(next.url); trying = null; exo.stop()
                if (candidates.any { it.url !in rejected }) tryNext() else sourceFailed()
            }
        }, 16_000)
    }

    /** Subtitles built into the stream that's loaded (ones found later need a reload to show up). */
    private var loadedSubs = emptySet<String?>()
    private data class PreparedMedia(
        val source: androidx.media3.exoplayer.source.MediaSource,
        val data: androidx.media3.datasource.DataSource.Factory,
        val headers: Map<String, String>, val subs: Set<String?>, val chrome: Boolean
    )

    private fun prepareMedia(s: Stream, target: StreamSource, tracks: List<Subtitle>, pages: Collection<String>): PreparedMedia {
        // Everything the page itself sent for this stream (cookies travel through the shared cookie jar).
        val headers = s.headers.filterKeys { k -> k.lowercase() !in setOf("range", "host", "content-length", "accept-encoding", "connection", "cookie") }.toMutableMap()
        // The page's own requests carry an Origin (the frame's site); some video servers refuse requests without it.
        if (headers.keys.none { it.equals("origin", true) }) headers.entries.firstOrNull { it.key.equals("referer", true) }?.value
            ?.let { runCatching { android.net.Uri.parse(it) }.getOrNull() }?.takeIf { it.scheme != null && it.host != null }
            ?.let { headers["Origin"] = "${it.scheme}://${it.host}" }
        val ua = headers.remove("User-Agent") ?: headers.remove("user-agent") ?: webView.settings.userAgentString
        // Streams caught from a page go through Chrome's own network engine (as the page itself would), with its cookies:
        // video servers behind Cloudflare refuse players that don't connect like a browser.
        val cronet = if (target.name !in Source.HELPED && !target.direct) Net.cronet(this) else null
        val http: androidx.media3.datasource.HttpDataSource.Factory = if (cronet != null) {
            CookieManager.getInstance().getCookie(s.url)?.takeIf { it.isNotBlank() }?.let { headers["Cookie"] = it }
            androidx.media3.datasource.cronet.CronetDataSource.Factory(cronet, streamExecutor)
                .setUserAgent(ua)
                .setDefaultRequestProperties(headers)
                .setConnectionTimeoutMs(15_000).setReadTimeoutMs(20_000)
        } else DefaultHttpDataSource.Factory()
            .setUserAgent(ua)
            .setDefaultRequestProperties(headers)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000).setReadTimeoutMs(20_000)
        val pageTracks = pages.filter { u -> tracks.none { it.url == u } }.take(4).mapIndexed { i, u -> Subtitle("Source ${i + 1}", "und", u) }
        val subs = (tracks + pageTracks).map { t ->
            val local = shiftedSubs[t.url]
            MediaItem.SubtitleConfiguration.Builder(if (local != null) android.net.Uri.fromFile(java.io.File(local)) else android.net.Uri.parse(t.url))
                .setId(t.url)
                .setMimeType(if (t.srt) MimeTypes.APPLICATION_SUBRIP else MimeTypes.TEXT_VTT)
                .setLanguage(t.lang.takeIf { it != "und" }).setLabel(t.label)
                .build()
        }
        val item = MediaItem.Builder().setUri(s.url)
            .setMimeType(if (s.hls) MimeTypes.APPLICATION_M3U8 else null)
            .setSubtitleConfigurations(subs)
            .build()
        val data: androidx.media3.datasource.DataSource.Factory = androidx.media3.datasource.DefaultDataSource.Factory(this, http)
            .let { if (target.name.startsWith("Wave")) UnwrapDataSource.Factory(it) else it }
        return PreparedMedia(DefaultMediaSourceFactory(data).createMediaSource(item), data, headers, subs.map { it.id }.toSet(), cronet != null)
    }

    private val streamExecutor = java.util.concurrent.Executors.newFixedThreadPool(4)
    private fun activateMedia(s: Stream, media: PreparedMedia) {
        viaChrome = media.chrome
        loadedSubs = media.subs
        if (s.url != speechUrl) { speechUrl = s.url; speech.reset(); fitFor.clear() }
        speech.seeked(0)
        lastHeaders = media.headers
        previewSource = { DefaultMediaSourceFactory(media.data).createMediaSource(MediaItem.Builder().setUri(s.url).setMimeType(if (s.hls) MimeTypes.APPLICATION_M3U8 else null).build()) }
        releasePreview()
    }
    private fun play(s: Stream) {
        val media = prepareMedia(s, source, subtitleTracks, pageSubs)
        activateMedia(s, media)
        exo.setMediaSource(media.source)
        exo.prepare()
        if (resumePoint == null && !resumeApplied && party == null) { resumeApplied = true; store.position(posKey())?.let { (p, dur) -> if (p > 30_000 && (dur <= 0 || p < dur - 60_000)) { exo.seekTo(p); resumedAt = p; main.postDelayed({ resumedAt = 0L }, 7000) } } }
        if (phase == Phase.FINDING && (fromCache || source.direct || source.name in Source.HELPED)) {
            val request = attempt
            main.postDelayed({
                if (request == attempt && phase == Phase.FINDING && trying === s) onStreamFailed()
            }, 18_000)
        }
    }

    private val shiftedSubs = mutableMapOf<String, String>()
    private var lastHeaders: Map<String, String> = emptyMap()

    /** Short clips from a page are ads; anything real takes the screen and the page is shut down. */
    private var cinemaTold = false

    private fun onReady() {
        val s = trying ?: return
        if (phase == Phase.NATIVE) return
        // Still in cinemas: say so once it starts, so a cinema-filmed copy isn't a surprise.
        if (!demo && kind == Kind.MOVIE && !cinemaTold && offlineId == null) {
            cinemaTold = true
            lifecycleScope.launch { Tmdb.cinema(id)?.let { Toast.makeText(this@PlayerActivity, cinemaNote(it), Toast.LENGTH_LONG).show() } }
        }
        val d = exo.duration
        if (offlineId != null) { phase = Phase.NATIVE; playerView.visibility = View.VISIBLE; store.position(posKey())?.let { (p, _) -> if (p > 30_000) exo.seekTo(p) }; exo.play(); return }
        if (!exo.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
            exo.stop()
            onStreamFailed()
            return
        }
        val wrong = (!source.direct && d != C.TIME_UNSET && d in 1 until 150_000) ||
            (runtimeMs > 0 && d != C.TIME_UNSET && d > 0 && kotlin.math.abs(d - runtimeMs).toDouble() / runtimeMs > 0.3)
        if (wrong && fromCache) { fromCache = false; exo.stop(); dropLink(); start(sourceIndex, auto, save = false, useCache = false); return }
        if (!source.direct && d != C.TIME_UNSET && d in 1 until 150_000) {
            rejected.add(s.url); trying = null; exo.stop()
            if ((recoveringBackup || source.name in Source.HELPED) && candidates.none { it.url !in rejected }) sourceFailed() else tryNext()
            return
        }
        val rt = runtimeMs
        if (rt > 0 && d != C.TIME_UNSET && d > 0 && kotlin.math.abs(d - rt).toDouble() / rt > 0.3) {
            // Far from the real runtime: this source is playing a different title.
            rejected.add(s.url); trying = null; exo.stop()
            if (candidates.any { it.url !in rejected }) tryNext() else sourceFailed()
            return
        }
        recoveringBackup = false
        phase = Phase.NATIVE
        score(sourceIndex, SystemClock.uptimeMillis() - startedAt)
        if (!demo && !counted && offlineId == null) {
            counted = true
            val t = title ?: Title(id, kind, name, "", null, null, null, 0.0)
            store.stat("play", t, t.genreIds.mapNotNull { Tmdb.GENRE_NAMES[it] })
        }
        val point = resumePoint?.takeIf { it.key == posKey() }
        resumePoint = null
        if (party == null && point != null) {
            resumeApplied = true
            point.forItem(posKey(), d)?.let { if (kotlin.math.abs(exo.currentPosition - it) > 250L) exo.seekTo(it) }
        } else playerView.visibility = View.VISIBLE
        if (party == null) store.position(posKey())?.let { (p, dur) -> if (p > 30_000 && (dur <= 0 || p < dur - 60_000)) { exo.seekTo(p); resumedAt = p; main.postDelayed({ resumedAt = 0L }, 7000) } }
        // Subtitles in the language picked at setup (or none).
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setPreferredTextLanguage(I18n.subLang.takeIf { it != "off" } ?: "en")
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, I18n.subLang == "off").build()
        if (party == null) exo.playWhenReady = point?.playing ?: true else partyReady()
        failedSources.remove(sourceIndex)
        rememberSource()
        PlaybackSettings.health.success(source.name)
        reconnects = 0
        // Keep manual show-wide preferences separate from per-episode playback history.
        if (!demo && offlineId == null && (kind != Kind.TV || !auto)) store.setSourceFor(title ?: Title(id, kind, name, "", null, null, null, 0.0), source.name)
        if (!demo && offlineId == null) saveLink(s)
        // Subtitles that arrived while the stream was still starting (slow finders like Amber) weren't in it: reload in place.
        if (offlineId == null && subtitleTracks.any { it.url !in loadedSubs }) main.postDelayed({
            if (phase == Phase.NATIVE && trying == s) { val pos = exo.currentPosition; val was = exo.playWhenReady; play(s); exo.seekTo(pos); exo.playWhenReady = was }
        }, 800)
        controlsVisible = true
        placeSubtitles()
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.onPause()
        webView.visibility = View.INVISIBLE; webView.isFocusable = false
    }

    private fun onStreamFailed() {
        cancelStandby()
        // Remembered link expired: forget it and find a fresh one the normal way.
        if (fromCache && phase != Phase.NATIVE) { fromCache = false; dropLink(); start(sourceIndex, auto, save = false, useCache = false); return }
        if (phase == Phase.NATIVE) {
            // Mid-film: reconnect to the same stream twice, then move to another source at the same spot.
            val pos = exo.currentPosition
            if (reconnects < 2) {
                reconnects++
                Toast.makeText(this, t("Reconnecting…"), Toast.LENGTH_SHORT).show()
                exo.prepare(); exo.seekTo(pos)
                return
            }
            reconnects = 0
            trying?.let { rejected.add(it.url) }
            trying = null
            dropLink()
            savePosition()
            Toast.makeText(this, t("Switching to another source…"), Toast.LENGTH_SHORT).show()
            auto = true; autoTried = 0
            if (offlineId == null && party == null && candidates.any { it.url !in rejected }) {
                resumePoint = ResumePoint(posKey(), pos, exo.playWhenReady)
                // The page is closed once playback starts. Its discovery callbacks can no longer help.
                attempt++
                phase = Phase.FINDING
                fromCache = false
                recoveringBackup = true
                tryNext()
                return
            }
            sourceFailed(); return
        }
        trying?.let { rejected.add(it.url) }
        trying = null
        if (recoveringBackup || source.direct || source.name in Source.HELPED) {
            if (candidates.any { it.url !in rejected }) tryNext() else sourceFailed()
            return
        }
        // A source whose links keep being refused (VIP's server answering 403): stop after three and move on.
        if (++refusals >= 3) { sourceFailed(); return }
        if (candidates.any { it.url !in rejected }) tryNext()
    }
    private var refusals = 0
    private var viaChrome = false

    /** Near the end of an episode: get the next one's subtitles, intro times and episode list ready. */
    private var preparedNext = ""
    private fun prepareNext() {
        val t = title ?: return
        if (t.kind != Kind.TV || phase != Phase.NATIVE) return
        val dur = exo.duration.takeIf { it != C.TIME_UNSET && it > 300_000 } ?: return
        if (exo.currentPosition < dur * 3 / 4) return
        val (s, e) = if (episodeCount in 1..episode && season < seasonCount) season + 1 to 1 else season to episode + 1
        if (preparedNext == "$s:$e") return
        preparedNext = "$s:$e"
        Prefetch.title(t, s, e)
        // Like Netflix: the next episode's stream is found now, so it starts the moment this one ends.
        lifecycleScope.launch {
            // The source playing this episode first (the next one starts there), then the usual two.
            val (name, p) = listOf(keepSource, Sources.first(kind, title?.year), Sources.second(kind, title?.year)).distinct().filterNot { it in plan.disabled }
                .firstNotNullOfOrNull { n -> Source.viaHelper(n, kind, id, s, e)?.let { n to it } } ?: return@launch
            preloaded = Triple("$name:$s:$e", p, SystemClock.uptimeMillis())
        }
    }
    /** The next episode's stream, found ahead of time: "source:season:episode", the stream, when it was found. */
    private var preloaded: Triple<String, Playable, Long>? = null

    private fun nextEpisode() {
        shrinkVideo(false)
        savePosition()
        if (episodeCount in 1..episode && season < seasonCount) { season += 1; episode = 1; lifecycleScope.launch { loadEpisodeInfo() } }
        else episode += 1
        updateLabel()
        title?.let { store.watched(it, season, episode) }
        runSmart()
        failedSources.clear()
        autoTried = 0
        partyEpisode()
        loadRuntime()
        startAutomatic(preferred = prefs.getString("working:" + posKey(), null) ?: keepSource, save = false)
    }

    private var smartPending: (() -> Unit)? = null
    private fun runSmart() { smartPending?.let { smartPending = null; it() } }
    private fun savePosition() {
        if (phase != Phase.NATIVE && pagePlayer == null) return
        val exo = active
        val dur = exo.duration.takeIf { it != C.TIME_UNSET } ?: 0
        val credits = segments.firstOrNull { it.type == "credits" }?.startMs?.takeIf { it > dur / 2 }
        // Reaching the credits counts as finished, so it won't "resume" into them.
        val pos = if (credits != null && exo.currentPosition >= credits) dur else exo.currentPosition
        store.savePosition(posKey(), pos, dur)
        if (dur > 0 && pos > dur - 90_000 && title?.kind == Kind.MOVIE) title?.let { store.finished(it) }
        // Smart downloads: finished a downloaded episode → remove it and download the next one.
        // (Done once you've moved on, never while it's still playing.)
        if (dur > 0 && pos >= dur - 60_000 && kind == Kind.TV) title?.let { t ->
            val nxt = if (episodeCount in 1..episode && season < seasonCount) season + 1 to 1 else if (episodeCount == 0 || episode < episodeCount) season to episode + 1 else null
            val s0 = season; val e0 = episode
            smartPending = { Downloads.finished(this, t, s0, e0, nxt) }
        }
    }

    private suspend fun loadEpisodeInfo() {
        try {
            episodesList = Tmdb.episodes(id, season)
            episodeCount = episodesList.size.takeIf { it > 0 } ?: Tmdb.episodeCount(id, season)
            seasonCount = Tmdb.seasonCount(id)
        } catch (_: Exception) { }
    }

    private fun playEpisode(e: Int) {
        savePosition()
        episode = e
        updateLabel()
        title?.let { store.watched(it, season, episode) }
        runSmart()
        failedSources.clear(); autoTried = 0
        partyEpisode()
        loadRuntime()
        startAutomatic(preferred = prefs.getString("working:" + posKey(), null) ?: keepSource, save = false)
    }

    /** Plays a finished download straight from the phone. */
    private fun playOffline(id: String) {
        val d = Downloads.find(this, id) ?: run { phase = Phase.FAILED; return }
        val info = DownloadInfo.from(d.request.data)
        val sub = info?.subtitle?.let { path ->
            MediaItem.SubtitleConfiguration.Builder(android.net.Uri.fromFile(java.io.File(path)))
                .setMimeType(MimeTypes.TEXT_VTT).setLanguage("en").setLabel("English").build()
        }
        val item = d.request.toMediaItem().buildUpon().setSubtitleConfigurations(listOfNotNull(sub)).build()
        speechUrl = null; speech.reset(); speech.seeked(0)
        exo.setMediaSource(DefaultMediaSourceFactory(UnwrapDataSource.Factory(androidx.media3.datasource.DefaultDataSource.Factory(this, Downloads.offlineFactory(this)))).createMediaSource(item))
        exo.prepare()
        previewSource = { DefaultMediaSourceFactory(UnwrapDataSource.Factory(androidx.media3.datasource.DefaultDataSource.Factory(this, Downloads.offlineFactory(this)))).createMediaSource(d.request.toMediaItem()) }
        trying = Stream(d.request.uri.toString(), emptyMap(), hls = true)
        status = "Playing from Downloads"
        lifecycleScope.launch { segments = withLearned(Segments.find(kind, this@PlayerActivity.id, season, episode)) }
    }

    private fun refreshDownloadLabel() {
        val t = title ?: return
        val d = Downloads.find(this, Downloads.idFor(t, season, episode))
        downloadLabelState = when {
            offlineId != null -> "Downloaded"
            d == null -> null
            d.state == androidx.media3.exoplayer.offline.Download.STATE_COMPLETED -> "Downloaded"
            d.state == androidx.media3.exoplayer.offline.Download.STATE_FAILED -> "Retry download"
            else -> "Downloading ${d.percentDownloaded.toInt().coerceAtLeast(0)}%"
        }
    }

    private fun startDownload() {
        val t = title ?: Title(id, kind, name, "", null, null, null, 0.0)
        val s = trying ?: return
        val existing = Downloads.find(this, Downloads.idFor(t, season, episode))
        if (existing != null && existing.state != androidx.media3.exoplayer.offline.Download.STATE_FAILED) {
            Toast.makeText(this, t(if (existing.state == androidx.media3.exoplayer.offline.Download.STATE_COMPLETED) "Already downloaded" else "Already downloading"), Toast.LENGTH_SHORT).show()
            return
        }
        val english = subtitleTracks.firstOrNull { it.lang == I18n.subLang } ?: subtitleTracks.firstOrNull { it.lang == "en" } ?: subtitleTracks.firstOrNull()
        Downloads.notificationChannel(this)
        Downloads.start(this, DownloadInfo(t, season, episode, lastHeaders, null), s.url, s.hls, english?.url) { err ->
            Toast.makeText(this, t(err ?: "Downloading — see Downloads"), Toast.LENGTH_SHORT).show()
            refreshDownloadLabel()
        }
    }

    /** Subtitles over a film playing on its page (Movio's player view is hidden then). */
    private val overSubs by lazy { SubtitleView(this).apply { visibility = View.GONE } }
    private val subView: SubtitleView? get() = if (pagePlayer != null) overSubs else playerView.subtitleView

    private fun applySubtitleStyle() {
        listOfNotNull(playerView.subtitleView, overSubs).forEach { styleSubs(it) }
    }

    private fun styleSubs(sv: SubtitleView) {
        val face = ResourcesCompat.getFont(this, R.font.jakarta_semibold)
        val fg = SubColors[subColorState].let { android.graphics.Color.argb((it.alpha * 255).toInt(), (it.red * 255).toInt(), (it.green * 255).toInt(), (it.blue * 255).toInt()) }
        val (bg, edge) = when (subStyleState) {
            0 -> android.graphics.Color.TRANSPARENT to CaptionStyleCompat.EDGE_TYPE_OUTLINE
            1 -> android.graphics.Color.TRANSPARENT to CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
            2 -> 0x8C000000.toInt() to CaptionStyleCompat.EDGE_TYPE_NONE
            else -> android.graphics.Color.BLACK to CaptionStyleCompat.EDGE_TYPE_NONE
        }
        sv.setStyle(CaptionStyleCompat(fg, bg, android.graphics.Color.TRANSPARENT, edge, android.graphics.Color.BLACK, face))
        sv.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * listOf(.85f, 1f, 1.25f, 1.5f)[subSizeState])
        sv.setApplyEmbeddedStyles(false)
    }

    /** Subtitles sit higher while the controls are showing so they never collide. */
    private fun placeSubtitles() {
        subView?.setBottomPaddingFraction(if (controlsVisible && (phase == Phase.NATIVE || pagePlayer != null)) .24f else SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION)
    }

    /** Manual timing on top of the automatic sync; applies instantly, no reload. */
    private fun shiftSubtitles(ms: Long) {
        subOffsetState = ms
        if (ownCues == null) Toast.makeText(this, t("Timing works on Movio's subtitles; pick one in CC"), Toast.LENGTH_SHORT).show()
        shownCues = null
    }

    // ---------- Movio's own subtitle drawing (external subtitles) ----------

    private val speech = SpeechTrack()
    private var speechUrl: String? = null
    private var ownCues: List<SubCue>? = null
    private var ownKey: String? = null
    private var ownFit = SubAligner.Fit(1.0, 0)
    private val fitFor = HashMap<String, SubAligner.Fit>()
    private val candidateCues = java.util.concurrent.ConcurrentHashMap<String, List<SubCue>>()
    var syncStatus by mutableStateOf("Listening to the film…")

    /**
     * Listens to the film, tries every English subtitle version against it, and keeps the one that
     * lines up best, with any frame-rate or delay mismatch corrected.
     */
    private suspend fun syncSubtitles() {
        val key = ownKey ?: run { syncStatus = "Pick a subtitle in CC"; return }
        if (speech.heard == 0 && exo.currentPosition > 60_000) { syncStatus = "Can't hear the film on this device; use Timing"; return }
        if (speech.heard < 600) { syncStatus = "Listening to the film…"; return }
        val cands = allSubs.filter { it.url == key || it.lang == (I18n.subLang.takeIf { l -> l != "off" } ?: "en") || it.lang == "und" }.take(10)
        val dir = java.io.File(cacheDir, "subs").apply { mkdirs() }
        val results = cands.mapNotNull { sub ->
            val cues = candidateCues[sub.url] ?: SubLoad.cues(dir, sub, lastHeaders).also { candidateCues[sub.url] = it }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { SubAligner.evaluate(cues, speech) }?.let { sub to it }
        }
        if (key != ownKey) return
        val current = results.firstOrNull { it.first.url == key }?.second
        val best = results.filter { it.second.sure }.maxByOrNull { it.second.quality }
        if (best != null && best.first.url != key && best.second.quality > (current?.quality ?: -1.0) + 0.08) {
            fitFor[best.first.url] = best.second.fit
            if (selectSub(best.first)) { syncStatus = "Switched to a better-matching version"; return }
        }
        val c = current ?: run { syncStatus = "Checking… (needs a few minutes of talking)"; return }
        if (!c.sure) { syncStatus = if (ownFit == SubAligner.Fit(1.0, 0)) "Checking… (needs a few minutes of talking)" else describe(ownFit); return }
        val changed = c.fit.scale != ownFit.scale || kotlin.math.abs(c.fit.offset - ownFit.offset) >= 300
        if (changed) { ownFit = c.fit; fitFor[key] = c.fit; shownCues = null; alignSegments(c.fit) }
        syncStatus = describe(c.fit)
    }

    private fun describe(f: SubAligner.Fit): String {
        val drift = when {
            kotlin.math.abs(f.scale - 1.0) < 0.0005 -> null
            f.scale > 1.03 || f.scale < 0.97 -> "frame rate fixed"
            else -> "slow drift fixed"
        }
        val shift = if (kotlin.math.abs(f.offset) >= 300) "%+.1fs".format(f.offset / 1000f) else null
        return "In sync" + (listOfNotNull(drift, shift).takeIf { it.isNotEmpty() }?.joinToString(", ", " (", ")") ?: "")
    }

    private fun matches(f: androidx.media3.common.Format, s: Subtitle) = f.id?.endsWith(s.url) == true || (f.label != null && f.label == s.label)

    private fun selectSub(s: Subtitle): Boolean {
        val g = exo.currentTracks.groups.firstOrNull { gr -> gr.type == C.TRACK_TYPE_TEXT && (0 until gr.length).any { matches(gr.getTrackFormat(it), s) } } ?: return false
        val i = (0 until g.length).first { matches(g.getTrackFormat(it), s) }
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(androidx.media3.common.TrackSelectionOverride(g.mediaTrackGroup, i)).build()
        return true
    }
    private var shownCues: List<SubCue>? = null
    private val allSubs get() = subtitleTracks + pageSubs.filter { u -> subtitleTracks.none { it.url == u } }.take(4).mapIndexed { i, u -> Subtitle("Source ${i + 1}", "und", u) }

    /** When the selected subtitle is one Movio added, load its lines so we can time them ourselves. */
    private fun pickOwnSubtitle(tracks: androidx.media3.common.Tracks) {
        val g = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
        val f = g?.let { gr -> (0 until gr.length).firstOrNull { gr.isTrackSelected(it) }?.let { gr.getTrackFormat(it) } }
        val sub = f?.let { fmt -> allSubs.firstOrNull { s -> fmt.id?.endsWith(s.url) == true } ?: allSubs.firstOrNull { it.label == fmt.label } }
        if (sub == null && f != null) syncStatus = "Built-in subtitles: use Timing if needed"
        if (sub == null) { ownCues = null; ownKey = null; shownCues = null; return }
        if (sub.url == ownKey) return
        ownKey = sub.url; ownCues = null; ownFit = fitFor[sub.url] ?: SubAligner.Fit(1.0, 0); shownCues = null
        syncStatus = fitFor[sub.url]?.let { describe(it) } ?: if (speech.heard < 600) "Listening to the film…" else "Checking…"
        lifecycleScope.launch {
            val cues = SubLoad.cues(java.io.File(cacheDir, "subs").apply { mkdirs() }, sub, lastHeaders)
            if (ownKey == sub.url && cues.isNotEmpty()) { ownCues = cues; renderOwnSubs() }
        }
    }

    private fun renderOwnSubs() {
        val cues = ownCues ?: return
        val view = subView ?: return
        val off = active.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        val t = ((active.currentPosition - subOffsetState - ownFit.offset) / ownFit.scale).toLong()
        val now = if (off) emptyList() else cues.filter { t >= it.start && t < it.end && !SubAd.containsMatchIn(it.text) }
        if (now == shownCues) return
        shownCues = now
        // Lines that overlap in time become one block (stacked), never drawn on top of each other.
        val text = now.takeLast(2).map { it.text }.distinct().joinToString("\n")
        view.setCues(if (text.isEmpty()) emptyList() else listOf(androidx.media3.common.text.Cue.Builder().setText(text).build()))
    }

    // ---------- Seek preview: a tiny muted second player at the lowest quality ----------

    private var previewSource: (() -> androidx.media3.exoplayer.source.MediaSource)? = null
    private var previewPlayer: ExoPlayer? = null
    private var previewTarget = -1L
    private val previewTexture by lazy { android.view.TextureView(this) }
    private val previewSeek = Runnable { previewPlayer?.let { if (previewTarget >= 0) it.seekTo(previewTarget) } }

    private fun preview(pos: Long?) {
        if (pos == null) { main.removeCallbacks(previewSeek); previewPlayer?.pause(); return }
        val p = previewPlayer ?: run {
            val src = previewSource ?: return
            ExoPlayer.Builder(this).build().apply {
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setMaxVideoSize(426, 240).setForceLowestBitrate(true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
                volume = 0f
                playWhenReady = false
                setVideoTextureView(previewTexture)
                setMediaSource(src())
                prepare()
                previewPlayer = this
            }
        }
        previewTarget = pos
        main.removeCallbacks(previewSeek)
        main.postDelayed(previewSeek, if (p.playbackState == Player.STATE_BUFFERING) 220 else 90)
    }

    private fun releasePreview() {
        main.removeCallbacks(previewSeek)
        previewPlayer?.release()
        previewPlayer = null
    }

    private val audio by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }


    // ---------- Watch party: this player follows everyone else's ----------
    private var party by mutableStateOf<PartyLink?>(null)
    private var partyHost = false
    private var partyStarted by mutableStateOf(false)
    private var partySynced = false
    private var partyQuiet = 0L
    private var partyRev by mutableIntStateOf(0)          // bumps when members change, so the overlay redraws
    private var partyLow by mutableStateOf(false)
    private var partyWait by mutableStateOf(true)
    private var partyReacts by mutableStateOf(true)
    private var partySheet by mutableStateOf(false)
    private var partyChatOpen by mutableStateOf(false)
    private val floats = androidx.compose.runtime.mutableStateListOf<Pair<Long, String>>()
    private val chatLines = androidx.compose.runtime.mutableStateListOf<Triple<Long, String, String>>()
    private var bufferJob: kotlinx.coroutines.Job? = null
    private var toldWaiting = true
    private var partyJumped = 0L

    private fun startParty(code: String, host: Boolean) {
        partyHost = host; partyStarted = !host
        partyLow = prefs.getBoolean("tg_low", false); partyWait = prefs.getBoolean("tg_wait", true)
        val link = PartyLink(code, I18n.name, Ping.deviceId(this)) { m -> onPartyMessage(m) }
        party = link
        link.open()
        lifecycleScope.launch { while (party === link) { kotlinx.coroutines.delay(1000); partyTick(link) } }
        applyLowData()
    }

    private fun quiet(ms: Long = 1500) { partyQuiet = SystemClock.uptimeMillis() + ms }
    private fun held(p: PartyLink) = partyWait && p.others.any { it.waiting }

    private fun onPartyMessage(m: org.json.JSONObject) {
        val p = party ?: return
        partyRev++
        when (m.optString("t")) {
            "hello" -> partyApply(first = true)
            "members" -> {
                m.optString("joined").takeIf { it.isNotBlank() }?.let { Toast.makeText(this, tf("{1} joined", it), Toast.LENGTH_SHORT).show() }
                m.optString("left").takeIf { it.isNotBlank() }?.let { Toast.makeText(this, tf("{1} left", it), Toast.LENGTH_SHORT).show() }
            }
            "state" -> {
                val st = p.st ?: return
                if (kind == Kind.TV && (st.s != season || st.e != episode)) { partyGoTo(st.s, st.e); return }
                val why = m.optString("why")
                if ((why == "play" || why == "pause") && m.optString("byId") != p.you)
                    Toast.makeText(this, tf(if (st.playing) "{1} pressed play" else "{1} paused", m.optString("by")), Toast.LENGTH_SHORT).show()
                partyApply(first = false)
            }
            "react" -> if (partyReacts) { val id = SystemClock.uptimeMillis(); floats += id to m.optString("e"); main.postDelayed({ floats.removeAll { it.first == id } }, 2600) }
            "chat" -> {
                val id = SystemClock.uptimeMillis()
                chatLines += Triple(id, m.optString("by"), m.optString("m"))
                if (chatLines.size > 30) chatLines.removeAt(0)
                if (!partyChatOpen) main.postDelayed({ if (!partyChatOpen) chatLines.removeAll { it.first == id } }, 7000)
            }
        }
    }

    /** Line this player up with the party: same moment, playing or paused. */
    private fun partyApply(first: Boolean) {
        val p = party ?: return
        val st = p.st ?: return
        // Everyone on the party's source, so the same second is the same picture.
        val want = Sources.all.indexOfFirst { it.name == st.src }
        if (want >= 0 && want != sourceIndex && want !in failedSources && phase != Phase.FINDING) { partySynced = false; start(want, automatic = true, save = false); return }
        if (phase != Phase.NATIVE) return
        if (kind == Kind.TV && (st.s != season || st.e != episode)) { partyGoTo(st.s, st.e); return }
        val at = p.expectedMs() ?: return
        quiet()
        if (kotlin.math.abs(exo.currentPosition - at) > if (first) 1000 else 1500) exo.seekTo(at.coerceAtLeast(0))
        exo.playWhenReady = st.playing && !held(p) && partyStarted
    }

    private fun partyReady() {
        val p = party ?: return
        partyApply(first = true)
        if (p.st == null && partyHost) exo.playWhenReady = false
        main.postDelayed({ partySynced = true }, 1200)
    }

    /** You pressed play or pause, or jumped: everyone follows. */
    private fun partyMine(why: String) {
        val p = party ?: return
        if (!partySynced || phase != Phase.NATIVE || SystemClock.uptimeMillis() < partyQuiet) return
        if (why == "pause" && held(p)) return
        val playing = if (why == "seek") p.st?.playing ?: exo.playWhenReady else exo.playWhenReady
        p.state(playing, exo.currentPosition, season, episode, why, source.name)
    }

    private fun partyBuffering(state: Int) {
        val p = party ?: return
        if (state == Player.STATE_BUFFERING) {
            bufferJob?.cancel()
            bufferJob = lifecycleScope.launch { kotlinx.coroutines.delay(1200); if (exo.playbackState == Player.STATE_BUFFERING && !toldWaiting && partyWait) { toldWaiting = true; p.waiting(true, exo.currentPosition) } }
        } else if (state == Player.STATE_READY) {
            bufferJob?.cancel()
            if (toldWaiting) { toldWaiting = false; p.waiting(false, exo.currentPosition) }
        }
    }

    /** Every second: wait for whoever is loading, start when everyone's in, and close small gaps unnoticed. */
    private fun partyTick(p: PartyLink) {
        if (phase != Phase.NATIVE) return
        val st = p.st
        if (partyHost && !partyStarted && p.others.isNotEmpty() && p.others.none { it.waiting } && exo.playbackState == Player.STATE_READY) {
            partyStarted = true; partySynced = true
            p.state(true, exo.currentPosition, season, episode, "start", source.name)
            return
        }
        if (st == null || !partyStarted) { if (exo.playWhenReady && !partyStarted) { quiet(); exo.playWhenReady = false }; return }
        if (held(p)) { if (exo.playWhenReady) { quiet(); exo.playWhenReady = false }; return }
        if (st.playing && !exo.playWhenReady) { quiet(); exo.seekTo(p.expectedMs() ?: exo.currentPosition); exo.playWhenReady = true; return }
        if (!st.playing || !exo.isPlaying) { exo.setPlaybackSpeed(1f); return }
        val d = (p.expectedMs() ?: return) - exo.currentPosition
        when {
            // Jump only now and then: on a slow connection, jumping again and again just keeps it loading.
            kotlin.math.abs(d) > 3000 && SystemClock.uptimeMillis() - partyJumped > 15_000 -> { partyJumped = SystemClock.uptimeMillis(); exo.setPlaybackSpeed(1f); quiet(); exo.seekTo(exo.currentPosition + d) }
            kotlin.math.abs(d) < 250 -> exo.setPlaybackSpeed(1f)
            else -> exo.setPlaybackSpeed(if (d > 0) 1.08f else 0.92f)
        }
    }

    private fun partyEpisode() {
        val p = party ?: return
        partySynced = false
        p.state(true, 0, season, episode, "next", source.name)
    }

    private fun partyGoTo(s: Int, e: Int) {
        if (s == season && e == episode) return
        savePosition()
        val newSeason = s != season
        season = s; episode = e
        if (newSeason) lifecycleScope.launch { loadEpisodeInfo() }
        updateLabel()
        title?.let { store.watched(it, season, episode) }
        failedSources.clear(); autoTried = 0; partySynced = false
        loadRuntime()
        start(Sources.index(keepSource), automatic = true, save = false)
    }

    private fun applyLowData() {
        if (!::exo.isInitialized) return
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().apply {
            val limit = if (partyLow && party != null) 480 else cap
            if (limit > 0) setMaxVideoSize(Int.MAX_VALUE, limit) else clearVideoSizeConstraints()
        }.build()
    }

    @Composable
    private fun PartyLayer(p: PartyLink) {
        @Suppress("UNUSED_VARIABLE") val rev = partyRev
        val tv = packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
        Box(Modifier.fillMaxSize()) {
            // Waiting: for them to join (host), or for whoever is loading.
            val loading = p.others.filter { it.waiting }
            val alone = partyHost && !partyStarted
            if (alone || (loading.isNotEmpty() && (p.st?.playing == true || p.st?.held == true))) {
                Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(Color.Black.copy(alpha = .96f), Color.Black.copy(alpha = .78f)))), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                        if (alone) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                p.code.forEach { c ->
                                    Box(Modifier.size(54.dp, 64.dp).clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = .08f)), contentAlignment = Alignment.Center) {
                                        Text(c.toString(), color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, style = jakarta())
                                    }
                                }
                            }
                            Spacer(Modifier.height(16.dp))
                            Text(if (p.others.isNotEmpty()) tf("{1} is getting ready…", p.others.first().name) else t("Waiting for them to join…"), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, style = jakarta())
                            Spacer(Modifier.height(6.dp))
                            Text(t("They can join from your invite, or by entering this code in Movio's Together tab"), color = Soft, fontSize = 14.sp, style = jakarta(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            Spacer(Modifier.height(18.dp))
                            val fr = remember { androidx.compose.ui.focus.FocusRequester() }
                            LaunchedEffect(Unit) { kotlinx.coroutines.delay(300); runCatching { fr.requestFocus() } }
                            PrimaryButton("Start now", R.drawable.ic_play_fill, Modifier.focusRequester(fr)) {
                                partyStarted = true; partySynced = true
                                p.state(true, exo.currentPosition, season, episode, "play", source.name)
                            }
                        } else {
                            Avatar(loading.first().name, 76.dp, 0)
                            Spacer(Modifier.height(16.dp))
                            Text(tf("Waiting for {1}…", loading.joinToString(", ") { it.name }), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, style = jakarta())
                            Spacer(Modifier.height(6.dp))
                            Text(t("You'll both carry on together in a moment."), color = Soft, fontSize = 14.sp, style = jakarta())
                        }
                    }
                }
            }
            // Top right: who's here, reactions, chat and settings (shown with the controls).
            androidx.compose.animation.AnimatedVisibility(controlsVisible || alone, modifier = Modifier.align(Alignment.TopEnd), enter = fadeIn(), exit = fadeOut()) {
                Row(Modifier.safeDrawingPadding().padding(top = if (tv) 18.dp else 12.dp, end = if (tv) 92.dp else 64.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val others = p.others
                    Text(if (others.isNotEmpty()) "● " + tf("Watching with {1}", others.joinToString(", ") { it.name }) else tf("Party {1}", p.code),
                        color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, style = jakarta(), maxLines = 1,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(Color(0x99070810)).padding(horizontal = 12.dp, vertical = 7.dp))
                    Row(Modifier.clip(RoundedCornerShape(50)).background(Color(0x99070810)).padding(3.dp)) {
                        listOf("❤️", "😂", "😮", "😢", "🔥").forEach { e ->
                            var f by remember { mutableStateOf(false) }
                            Box(Modifier.size(if (tv) 40.dp else 34.dp).clip(RoundedCornerShape(50)).background(if (f) Color.White.copy(alpha = .22f) else Color.Transparent)
                                .onFocusChanged { f = it.isFocused }.clickable { p.react(e) }, contentAlignment = Alignment.Center) {
                                Text(e, fontSize = if (tv) 20.sp else 17.sp)
                            }
                        }
                    }
                    GlassIcon(R.drawable.ic_people, size = 38.dp) { partyChatOpen = !partyChatOpen }
                    GlassIcon(R.drawable.ic_settings, size = 38.dp) { partySheet = true }
                }
            }
            // Reactions float up the right side.
            floats.forEach { (id, e) -> key(id) { FloatingReaction(e, Modifier.align(Alignment.BottomEnd)) } }
            // Chat: newest messages bottom-left (phone: a box to type in when open).
            Column(Modifier.align(Alignment.BottomStart).safeDrawingPadding().padding(start = 20.dp, bottom = if (controlsVisible) 120.dp else 30.dp).widthIn(max = 300.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                chatLines.takeLast(if (partyChatOpen) 8 else 3).forEach { (_, by, m) ->
                    Text("$by: $m", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, style = jakarta(),
                        modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xCC161722)).padding(horizontal = 12.dp, vertical = 7.dp))
                }
                if (partyChatOpen) {
                    var msg by remember { mutableStateOf("") }
                    // TV: land on the box, so OK brings up the on-screen keyboard.
                    val boxFocus = remember { androidx.compose.ui.focus.FocusRequester() }
                    LaunchedEffect(Unit) { if (tv) { kotlinx.coroutines.delay(150); runCatching { boxFocus.requestFocus() } } }
                    val sendIt = { if (msg.isNotBlank()) { p.chat(msg.trim()); msg = "" } }
                    // A real Send button too: some keyboards (Samsung in landscape) never fire their own send key.
                    Row(Modifier.imePadding(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        androidx.compose.foundation.text.BasicTextField(msg, { msg = it.take(300) }, singleLine = true,
                            textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 14.sp, fontFamily = Jakarta),
                            cursorBrush = androidx.compose.ui.graphics.SolidColor(Violet),
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { sendIt() }, onDone = { sendIt() }, onGo = { sendIt() }),
                            modifier = Modifier.width(220.dp).focusRequester(boxFocus).clip(RoundedCornerShape(14.dp)).background(Color(0xE6161722)).padding(horizontal = 12.dp, vertical = 10.dp),
                            decorationBox = { inner -> if (msg.isEmpty()) Text(t("Message…"), color = Muted, fontSize = 14.sp, style = jakarta()); inner() })
                        Box(Modifier.size(40.dp).clip(CircleShape).background(if (msg.isNotBlank()) Color.White else Color(0xE6161722)).clickable { sendIt() }
                            .semantics { contentDescription = "Send" }, contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.ic_send), null, tint = if (msg.isNotBlank()) Ink else Muted, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
            if (partySheet) androidx.compose.ui.window.Dialog(onDismissRequest = { partySheet = false }) {
                Column(Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Color(0xF5121319)).padding(20.dp)) {
                    Label("Party settings")
                    Spacer(Modifier.height(12.dp))
                    ToggleRow("Low data for me", "Lower quality on this device only. The others still get full quality.", partyLow) { partyLow = it; prefs.edit().putBoolean("tg_low", it).apply(); applyLowData() }
                    ToggleRow("Wait for each other", "Pause everyone's screen if one of you is loading", partyWait) { partyWait = it; prefs.edit().putBoolean("tg_wait", it).apply() }
                    ToggleRow("Show reactions", "", partyReacts) { partyReacts = it }
                    Spacer(Modifier.height(8.dp))
                    Text(tf("Party code: {1}", p.code), color = Soft, fontSize = 14.sp, fontWeight = FontWeight.Bold, style = jakarta())
                    Spacer(Modifier.height(14.dp))
                    GhostButton("Leave the party", null, Modifier.fillMaxWidth()) { partySheet = false; p.close(); party = null; applyLowData(); exo.setPlaybackSpeed(1f) }
                }
            }
        }
    }

    @Composable
    private fun FloatingReaction(e: String, modifier: Modifier) {
        val rise = remember { androidx.compose.animation.core.Animatable(0f) }
        val x = remember { (40..130).random() }
        LaunchedEffect(Unit) { rise.animateTo(1f, androidx.compose.animation.core.tween(2500, easing = androidx.compose.animation.core.LinearOutSlowInEasing)) }
        Text(e, fontSize = 40.sp, modifier = modifier.padding(end = x.dp, bottom = 90.dp).graphicsLayer {
            translationY = -rise.value * 260.dp.toPx(); alpha = if (rise.value < .12f) rise.value / .12f else 1f - (rise.value - .12f) / .88f
            scaleX = .7f + .4f * kotlin.math.min(1f, rise.value * 6); scaleY = scaleX
        })
    }

    /** Credits: the video slides into the top-left corner (Netflix style) while Up next fills the screen. */
    private var demo = false
    private var shrunk = false
    private fun shrinkVideo(on: Boolean) {
        if (on == shrunk) return
        shrunk = on
        val d = resources.displayMetrics.density
        playerView.pivotX = 0f; playerView.pivotY = 0f
        playerView.animate().scaleX(if (on) .44f else 1f).scaleY(if (on) .44f else 1f)
            .translationX(if (on) 40 * d else 0f).translationY(if (on) 40 * d else 0f)
            .setDuration(420).setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
        playerView.subtitleView?.visibility = if (on) View.INVISIBLE else View.VISIBLE
    }

    private val host = object : PlayerHost {
        override val label get() = this@PlayerActivity.label
        override val source get() = if (offlineId != null) "Downloaded" else this@PlayerActivity.source.name
        override val isTv get() = kind == Kind.TV
        override val season get() = this@PlayerActivity.season
        override val episode get() = this@PlayerActivity.episode
        override val episodes get() = episodesList
        override val hasNext get() = kind == Kind.TV && offlineId == null && (episodeCount == 0 || episode < episodeCount || season < seasonCount)
        override val aspectName get() = listOf("Fit", "Fill", "Stretch")[aspect]
        override val downloadLabel get() = downloadLabelState
        override val subSize get() = subSizeState
        override val subStyle get() = subStyleState
        override val subColor get() = subColorState
        override val subOffset get() = subOffsetState
        override val subSync get() = syncStatus
        override val autoplay get() = store.autoplayNext
        override val autoSkip get() = store.autoSkip
        override val segments get() = this@PlayerActivity.segments
        override val nightMode get() = nightOn
        override fun toggleNightMode() { nightOn = !nightOn; prefs.edit().putBoolean("night", nightOn).apply(); applyNight() }
        override val previewView: View? get() = if (previewSource != null) previewTexture else null
        override fun preview(posMs: Long?) = this@PlayerActivity.preview(posMs)
        override fun back() = finish()
        override fun next() = nextEpisode()
        override fun shrink(on: Boolean) = shrinkVideo(on)
        override val demo get() = this@PlayerActivity.demo
        override fun web() = showWeb(reload = true)
        override fun sources() { sourcesOpen = true }
        override fun download() = startDownload()
        override fun playEpisode(e: Int) = this@PlayerActivity.playEpisode(e)
        override fun cycleAspect() {
            aspect = (aspect + 1) % 3
            playerView.resizeMode = listOf(AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_ZOOM, AspectRatioFrameLayout.RESIZE_MODE_FILL)[aspect]
        }
        override fun brightness(delta: Float): Float {
            val lp = window.attributes
            val cur = if (lp.screenBrightness < 0) .5f else lp.screenBrightness
            lp.screenBrightness = (cur + delta).coerceIn(.02f, 1f)
            window.attributes = lp
            return lp.screenBrightness
        }
        private var vol = -1f
        override fun volume(delta: Float): Float {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (vol < 0) vol = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
            vol = (vol + delta).coerceIn(0f, 1f)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (vol * max).toInt(), 0)
            return vol
        }
        override fun setSubSize(i: Int) { subSizeState = i; store.subSize = i; applySubtitleStyle() }
        override fun setSubStyle(i: Int) { subStyleState = i; store.subStyle = i; applySubtitleStyle() }
        override fun setSubColor(i: Int) { subColorState = i; store.subColor = i; applySubtitleStyle() }
        override fun setSubOffset(ms: Long) = shiftSubtitles(ms)
    }

    /** Media keys work anywhere in the player; the arrows and OK are handled by the controls. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (filmPlayer != null) return filmPlayer?.handleKey(event) == true || super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && phase == Phase.NATIVE && !sourcesOpen) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> { if (active.isPlaying) active.pause() else active.play(); controlsVisible = true; return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { active.seekTo(active.currentPosition + 10_000); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { active.seekTo((active.currentPosition - 10_000).coerceAtLeast(0)); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun immersive() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && phase == Phase.WEB) {
            webBar = true
            main.removeCallbacksAndMessages("bar")
            main.postAtTime({ webBar = false }, "bar", SystemClock.uptimeMillis() + 4000)
        }
        return super.dispatchTouchEvent(ev)
    }

    // ---------- Page ----------

    /** Called from every frame of a source page (sniff.js / player.js). */
    inner class Bridge {
        @JavascriptInterface
        fun stream(url: String, page: String) = found(url, page, hls = true)

        /** The page's film, twice a second (see [PagePlayer]). */
        @JavascriptInterface
        fun pageState(pos: Double, dur: Double, paused: Boolean, waiting: Boolean) {
            main.post { pagePlayer?.update((pos * 1000).toLong(), if (dur.isFinite()) (dur * 1000).toLong() else 0L, paused, waiting) }
        }

        @JavascriptInterface
        fun video(url: String, page: String) = found(url, page, hls = false)

        @JavascriptInterface
        fun state(s: String) {}

        @JavascriptInterface
        fun playing() {
            main.post { if (source.name in PAGE_PLAYED && phase == Phase.FINDING && !source.direct) enterPage() }
            main.postDelayed({ if (phase == Phase.FINDING && trying == null && !source.direct) showWeb(reload = false) }, 2500)
        }

        private fun found(url: String, page: String, hls: Boolean) {
            val host = android.net.Uri.parse(url).host ?: return
            if (AdBlock.blocks(host)) return
            val p = android.net.Uri.parse(page)
            val origin = "${p.scheme}://${p.host}"
            // The full page address, pass and all (as the iPhone sends): some video servers check it and refuse the bare site.
            val headers = mapOf("Referer" to page, "Origin" to origin)
            main.post { val token = attempt; if (phase == Phase.FINDING || phase == Phase.WEB) if (token == attempt) onCandidate(Stream(url, headers, hls)) }
        }
    }

    private val empty get() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    private fun sameSite(a: String, b: String): Boolean {
        fun root(h: String) = h.split('.').takeLast(2).joinToString(".")
        return a.isNotEmpty() && b.isNotEmpty() && root(a) == root(b)
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            // Ad windows open (some players won't play until theirs has) but are never shown and close at once.
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            setSupportZoom(false)
            userAgentString = userAgentString.replace("; wv", "").replace(Regex("Version/\\d+\\.\\d+ "), "")
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.setBackgroundColor(android.graphics.Color.BLACK)
        webView.overScrollMode = View.OVER_SCROLL_NEVER
        webView.isVerticalScrollBarEnabled = false
        webView.isHorizontalScrollBarEnabled = false
        webView.setOnLongClickListener { true }
        webView.addJavascriptInterface(Bridge(), "MovioPlayer")

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(webView, feelJs, setOf("*"))
            WebViewCompat.addDocumentStartJavaScript(webView, sniffJs, setOf("*"))
            WebViewCompat.addDocumentStartJavaScript(webView, playerJs, setOf("*"))
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (url == null || url == "about:blank") return
                view?.evaluateJavascript(feelJs, null)
                view?.evaluateJavascript(playerJs, null)
                CookieManager.getInstance().flush()
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: android.webkit.WebResourceError?) {
                if (request?.isForMainFrame == true && phase == Phase.FINDING && !source.direct) sourceFailed()
            }

            // Every request from every frame passes here: ads are dropped, video playlists are caught.
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val uri = request?.url ?: return null
                val host = uri.host ?: return null
                if (!sameSite(host, pageHost) && AdBlock.blocks(host)) return empty
                val u = uri.toString()
                val path = (uri.path ?: "").lowercase()
                if ((path.endsWith(".vtt") || path.endsWith(".srt")) && !AdBlock.blocks(host)) main.post { if (phase == Phase.FINDING) pageSubs.add(u) }
                // A page handing over a plain video file (e.g. Vidsrc HD's "dash-proxy?url=….mp4").
                if (u.contains("proxy?url=", ignoreCase = true) && u.contains(".mp4", ignoreCase = true)) {
                    val headers = request.requestHeaders.orEmpty()
                    main.post { if (phase == Phase.FINDING || phase == Phase.WEB) onCandidate(Stream(u, headers, hls = false)) }
                } else
                if (u.contains(".m3u8", ignoreCase = true) || Regex("/(stream|master|playlist|manifest)(\\.\\w+)?$").containsMatchIn(path) ||
                    (path.contains("/hls/") && !Regex("\\.(ts|m4s|mp4|aac|key|jpg|jpeg|png|webp|gif|vtt|js|css)$").containsMatchIn(path))) {
                    val headers = request.requestHeaders.orEmpty()
                    main.post { if (phase == Phase.FINDING || phase == Phase.WEB) onCandidate(Stream(u, headers, hls = true)) }
                }
                return null
            }

            // The page may follow its own redirects but never jump to another site (ad redirects).
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val h = request?.url?.host.orEmpty()
                if (AdBlock.blocks(h)) return true
                if (request?.isForMainFrame == false) return false
                if (sameSite(h, pageHost)) return false
                if (request?.isRedirect == true && request.hasGesture() == false) { pageHost = h; return false }
                return true
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                (view?.parent as? ViewGroup)?.removeView(view)
                view?.destroy()
                if (phase != Phase.NATIVE) finish()
                return true
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean {
                val sink = WebView(this@PlayerActivity)
                sink.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView?, r: WebResourceRequest?) = true
                }
                (resultMsg?.obj as? WebView.WebViewTransport)?.webView = sink
                resultMsg?.sendToTarget()
                main.postDelayed({ runCatching { sink.stopLoading(); sink.destroy() } }, 1500)
                // …then press play again, as you would after closing the ad tab.
                main.postDelayed({ if (phase == Phase.FINDING && trying == null) tapCentre() }, 1800)
                return true
            }
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customView != null) return
                customView = view
                fullscreen.addView(view, FrameLayout.LayoutParams(-1, -1))
                fullscreen.visibility = View.VISIBLE
                immersive()
            }

            override fun onHideCustomView() {
                val v = customView ?: return
                fullscreen.removeView(v)
                customView = null
                fullscreen.visibility = View.GONE
                immersive()
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (filmPlayer != null) return
        // TV has no PiP: the small window stayed over the launcher and kept playing.
        if (!tvDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && (phase == Phase.NATIVE && exo.isPlaying || phase == Phase.WEB)) {
            try { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()) } catch (_: Exception) { }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (filmPlayer != null) return
        pip = isInPictureInPictureMode
        // Back from the PiP window only one player may keep going: the one on screen. Shortcut: not reproduced on a device yet.
        if (!isInPictureInPictureMode) { if (phase == Phase.WEB) exo.pause() else pagePlayer?.pause() }
    }

    override fun onStart() { super.onStart(); party?.wake() }

    override fun onStop() {
        if (filmPlayer != null) { super.onStop(); return }
        cancelStandby()
        super.onStop()
        savePosition()
        if (phase == Phase.NATIVE) store.leftAt = System.currentTimeMillis()
        if (!(Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode)) { exo.pause(); pagePlayer?.pause() }
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        if (filmPlayer != null) {
            filmPlayer?.release()
            streamExecutor.shutdown()
            super.onDestroy()
            return
        }
        cancelStandby()
        if (isFinishing) { savePosition(); runSmart(); Ping.stopped(this) }
        party?.close(); party = null
        try { night?.release() } catch (_: Exception) {}
        savePosition()
        main.removeCallbacksAndMessages(null)
        releasePreview()
        exo.release()
        streamExecutor.shutdown()
        try {
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        } catch (_: Exception) { }
        super.onDestroy()
    }
}


/** Thin sweeping gradient bar for the loading screen. */
@Composable
private fun LoadingBar() {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "load")
    val x by t.animateFloat(-.4f, 1f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(1100)), label = "x")
    Box(Modifier.width(180.dp).height(3.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = .15f))) {
        Box(Modifier.offset(x = 180.dp * x).width(72.dp).height(3.dp).background(Brand, RoundedCornerShape(50)))
    }
}

/** A web address inside a subtitle line means it's an ad, not dialogue. */
private val SubAd = Regex("(?i)(https?://|www\\.|\\b[a-z0-9-]{2,}\\.(ru|com|net|org|io|tv|to|me|xyz|cc|info|co|top|live|site|online|club|vip)\\b)")
