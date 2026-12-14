package com.g41us.movio

import android.Manifest
import android.content.Intent
import android.graphics.Color as AColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.WebStorage
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import coil.Coil
import coil.ImageLoader
import coil.disk.DiskCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface Screen {
    data class Details(val title: Title) : Screen
    data class People(val person: Person) : Screen
    data class Platform(val id: Int) : Screen
    data object Settings : Screen
    data object Downloads : Screen
}

class MainActivity : ComponentActivity() {
    private val openRequest = mutableStateOf<Title?>(null)

    // Linked devices: bring in changes when Movio opens, send ours when it goes to the background.
    override fun onResume() { super.onResume(); Store.get(this).pushNow() }
    override fun onPause() { super.onPause(); Store.get(this).pushNow() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AColor.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        I18n.init(this)
        // Screenshot check only: open the player's Up next screen without playing anything.
        if (intent.getBooleanExtra("demo_upnext", false)) startActivity(Intent(this, PlayerActivity::class.java)
            .putExtra("id", 1399).putExtra("kind", "TV").putExtra("name", "Game of Thrones").putExtra("s", 1).putExtra("e", 2).putExtra("demo", true))
        Tmdb.kids = Store.get(this).kids
        // Android closes Movio in the background (e.g. when another app opens); if it was playing a moment ago, go back to it.
        val store = Store.get(this)
        if (savedInstanceState == null && intent.getStringExtra("open_kind") == null && System.currentTimeMillis() - store.leftAt < 10 * 60_000L) {
            store.continueWatching.firstOrNull()?.let { p ->
                val (pos, dur) = store.position(store.posKey(p.title, p.season, p.episode)) ?: (0L to 0L)
                if (pos > 30_000 && (dur <= 0 || pos < dur - 60_000)) PlayerActivity.start(this, p.title, p.season, p.episode)
            }
        }
        AdBlock.warm(this)
        Ping.open(this)
        Tmdb.diskDir = File(filesDir, "tmdb").apply { mkdirs() }
        // Load the browser engine now, so the first Play doesn't pay for it.
        window.decorView.post { try { android.webkit.WebView(this).destroy() } catch (_: Exception) { } }
        Coil.setImageLoader(
            ImageLoader.Builder(this)
                // TV boxes: lighter bitmaps and a quicker fade keep scrolling smooth.
                .crossfade(if (packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)) 150 else 300)
                .allowRgb565(packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK))
                .diskCache { DiskCache.Builder().directory(cacheDir.resolve("images")).maxSizePercent(.04).build() }
                .build()
        )
        NewEpisodesWorker.schedule(this)
        handle(intent)
        setContent { App(openRequest) }
    }

    /** Whatever the remote is on, Up/Down that goes nowhere scrolls the page instead. */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (super.dispatchKeyEvent(event)) return true
        if (event.action != android.view.KeyEvent.ACTION_DOWN) return false
        return when (event.keyCode) {
            android.view.KeyEvent.KEYCODE_DPAD_DOWN -> TvScroll.nudge(true)
            android.view.KeyEvent.KEYCODE_DPAD_UP -> TvScroll.nudge(false)
            else -> false
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** A new-episode notification opens that show's page. */
    private fun handle(intent: Intent?) {
        val id = intent?.getIntExtra("open_id", 0) ?: 0
        val kind = intent?.getStringExtra("open_kind") ?: return
        if (id > 0) openRequest.value = Store.get(this).myList.firstOrNull { it.id == id && it.kind.name == kind }
            ?: Title(id, Kind.valueOf(kind), "", "", null, null, null, 0.0)
    }
}

@Composable
fun App(openRequest: androidx.compose.runtime.MutableState<Title?>) {
    val context = LocalContext.current
    val store = remember { Store.get(context) }
    val scope = rememberCoroutineScope()
    val isTv = remember { context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK) ||
        (context.getSystemService(android.app.UiModeManager::class.java)?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION) }
    val wide = isTv || LocalConfiguration.current.screenWidthDp >= 840
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    val stack = remember { mutableStateListOf<Screen>() }
    var update by remember { mutableStateOf<UpdateState>(UpdateState.Idle) }
    var apk by remember { mutableStateOf<File?>(null) }
    var splash by remember { mutableStateOf(true) }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(splash, I18n.setupDone) {
        if (splash || !I18n.setupDone) return@LaunchedEffect  // not over the first-time setup
        if (Build.VERSION.SDK_INT >= 33 && store.alerts &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    LaunchedEffect(stack.size) { if (stack.isNotEmpty()) Boot.ready = true }
    // Every new version is required: if one is out, Movio waits on the update screen until it's installed.
    var required by remember { mutableStateOf<String?>(null) }
    // Checked at launch and every time Movio comes back to the front (it may have sat in the background for days).
    var resumes by remember { mutableIntStateOf(0) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) resumes++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(resumes) {
        if (required != null) return@LaunchedEffect
        required = try { withContext(Dispatchers.IO) { Updates.latest() }?.versionName } catch (_: Exception) { null }
    }
    // Also every 20 minutes while Movio stays open (a TV can sit on it for days).
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(20 * 60_000L); resumes++ } }
    // No internet at launch: go straight to Downloads.
    LaunchedEffect(Unit) {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val online = cm?.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        if (!online && Downloads.all(context).isNotEmpty()) stack.add(Screen.Downloads)
    }
    LaunchedEffect(openRequest.value) { openRequest.value?.let { stack.add(Screen.Details(it)); openRequest.value = null } }

    val top = stack.lastOrNull()
    BackHandler(enabled = top != null || tab != Tab.HOME) {
        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) else tab = Tab.HOME
    }

    fun open(t: Title) { stack.add(Screen.Details(t)) }
    fun play(t: Title) {
        val last = store.lastEpisode(t)
        if (t.kind == Kind.TV && last != null) PlayerActivity.start(context, t, last.season, last.episode)
        else PlayerActivity.start(context, t, 1, 1)
    }
    fun trailer(key: String) {
        val app = Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$key"))
        try { context.startActivity(app) } catch (_: Exception) {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$key")))
        }
    }
    fun onUpdate() {
        apk?.let { if (it.exists()) { Updates.install(context, it); return } }
        scope.launch {
            update = UpdateState.Checking
            update = try {
                val info = withContext(Dispatchers.IO) { Updates.latest() }
                if (info == null) UpdateState.UpToDate else {
                    update = UpdateState.Downloading(info.versionName, 0)
                    val file = withContext(Dispatchers.IO) {
                        Updates.download(context, info) { progress -> scope.launch { update = UpdateState.Downloading(info.versionName, progress.pct, progress.bytesPerSecond, progress.secondsRemaining) } }
                    }
                    apk = file
                    if (!Updates.install(context, file)) Toast.makeText(context, t("Allow Movio to install updates, then tap Install update"), Toast.LENGTH_LONG).show()
                    UpdateState.Ready(info.versionName)
                }
            } catch (e: Exception) { UpdateState.Failed(e.message ?: "Couldn't check for updates. Try again.") }
        }
    }

    // TV: a compact, airy layout (smaller than the phone's scale), like the web app on a big screen.
    val base = androidx.compose.ui.platform.LocalDensity.current
    val density = if (isTv) androidx.compose.ui.unit.Density(base.density * .8f, base.fontScale * 1.15f) else base  // compact layout, but text big enough to read from the sofa
    val dir = if (I18n.rtl) androidx.compose.ui.unit.LayoutDirection.Rtl else androidx.compose.ui.unit.LayoutDirection.Ltr
    CompositionLocalProvider(LocalWide provides wide, LocalTv provides isTv, androidx.compose.ui.platform.LocalDensity provides density,
        androidx.compose.ui.platform.LocalLayoutDirection provides dir) {
    if (required != null) {
        BackHandler { (context as? android.app.Activity)?.finish() }
        // Don't wait for a tap: start fetching it straight away, then open the installer.
        LaunchedEffect(Unit) { if (update is UpdateState.Idle || update is UpdateState.UpToDate) onUpdate() }
        // Came back without installing: put the installer straight back up.
        LaunchedEffect(resumes) { if (update is UpdateState.Ready) onUpdate() }
        Box(Modifier.fillMaxSize()) {
            ForceUpdate(update) { onUpdate() }
            if (splash) Splash { splash = false }
        }
        return@CompositionLocalProvider
    }
    // First launch: name, language and subtitles before anything loads, so it all comes in the right language.
    if (!I18n.setupDone) {
        Box(Modifier.fillMaxSize().background(Ink)) {
            SetupScreen(store, ready = !splash) { }
            if (splash) Splash { splash = false }
        }
        return@CompositionLocalProvider
    }
        val bar: @Composable () -> Unit = {
                TopBar(
                    title = when {
                        top is Screen.Settings -> "Settings"
                        top is Screen.Downloads -> "Downloads"
                        top is Screen.Details || top is Screen.People || top is Screen.Platform -> null
                        tab == Tab.SEARCH -> "Search"
                        tab == Tab.LIST -> "My List"
                        else -> null
                    },
                    onBack = if (top != null) ({ stack.removeAt(stack.lastIndex) }) else null,
                    settingsActive = top is Screen.Settings,
                    tab = if (top == null) tab else null,
                    onTab = { t -> stack.clear(); tab = t },
                    onSettings = { if (top is Screen.Settings) stack.removeAt(stack.lastIndex) else stack.add(Screen.Settings) },
                )
        }
        var railOpen by remember { mutableStateOf(false) }
        val pageFocus = remember { androidx.compose.ui.focus.FocusRequester() }
        val overlayFocus = remember { androidx.compose.ui.focus.FocusRequester() }
        var wantPage by remember { mutableStateOf(0) }
        Box(Modifier.fillMaxSize().background(Ink)) {
            // TV: pages run full width (pictures go behind the menu icons); the clock heads each page.
            // ▶ from the menu returns to whatever you were on in the page.
            Box(Modifier.fillMaxSize().then(if (isTv) Modifier.tvPage(pageFocus) else Modifier)) {
            CompositionLocalProvider(LocalTopBar provides if (isTv) ({ TvHeader() }) else null) {
            // The tab's page stays alive under anything opened on top of it, so Back is instant
            // (no rebuilding the whole home screen) and lands on the card you were on.
            val baseFocus = remember { androidx.compose.ui.focus.FocusRequester() }
            Box(Modifier.fillMaxSize()
                .then(if (top != null) Modifier.graphicsLayer { alpha = 0f } else Modifier)
                .coveredPage(baseFocus, covered = top != null)) {
            CompositionLocalProvider(LocalCovered provides (top != null)) {
            AnimatedContent(tab, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) }, label = "tab") { s ->
                when (s) {
                    Tab.HOME -> FeedScreen(null, store, ::open, ::play, onPlatform = { stack.add(Screen.Platform(it)) }) { stack.add(Screen.Downloads) }
                    Tab.MOVIES -> FeedScreen(Kind.MOVIE, store, ::open, ::play) { stack.add(Screen.Downloads) }
                    Tab.TV -> FeedScreen(Kind.TV, store, ::open, ::play) { stack.add(Screen.Downloads) }
                    Tab.TOGETHER -> TogetherScreen { t, s, e, room -> PlayerActivity.start(context, t, s, e, party = room) }
                    Tab.LIVE -> LiveScreen()
                    Tab.SEARCH -> SearchScreen(::open)
                    Tab.LIST -> MyListScreen(store, ::open) { stack.add(Screen.Downloads) }
                    else -> {}
                }
            }
            }
            }
            // ▶ from the menu (or picking a page in it): into the page that's showing, never the one hidden underneath.
            LaunchedEffect(wantPage) {
                if (wantPage == 0) return@LaunchedEffect
                repeat(6) {
                    kotlinx.coroutines.delay(90)
                    if (runCatching { (if (top != null) overlayFocus else baseFocus).requestFocus() }.isSuccess && !railOpen) return@LaunchedEffect
                }
            }
            LaunchedEffect(top == null) { if (top == null && isTv) { kotlinx.coroutines.delay(60); runCatching { baseFocus.requestFocus() } } }
            AnimatedContent(top, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) }, label = "screen") { s ->
                // Opaque and catches touches, so nothing reaches the page kept alive underneath.
                if (s != null) Box(Modifier.fillMaxSize().background(Ink).pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
                    .focusRequester(overlayFocus).focusGroup()) {
                when (s) {
                    is Screen.Details -> DetailsScreen(s.title, store, ::open, { p -> stack.add(Screen.People(p)) }, ::trailer) { t, se, ep -> PlayerActivity.start(context, t, se, ep) }
                    is Screen.People -> PersonScreen(s.person, ::open)
                    is Screen.Platform -> PlatformScreen(s.id, ::open)
                    Screen.Downloads -> DownloadsScreen { info, id -> PlayerActivity.start(context, info.title, info.season, info.episode, offline = id) }
                    Screen.Settings -> SettingsScreen(
                        Updates.installedName(context), update, AdBlock.size, store,
                        onLanguage = { (context as? android.app.Activity)?.recreate() },
                        onDownloads = { stack.add(Screen.Downloads) },
                        onAlerts = { on ->
                            if (on && Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                        },
                        onUpdate = ::onUpdate,
                    ) {
                        context.cacheDir.resolve("images").deleteRecursively()
                        WebStorage.getInstance().deleteAllData()
                        Toast.makeText(context, t("Cache cleared"), Toast.LENGTH_SHORT).show()
                    }
                    else -> {}
                }
                }
            }
            }
            }
            if (isTv) {
                // Menu open: the page fades back.
                androidx.compose.animation.AnimatedVisibility(railOpen, enter = fadeIn(tween(200)), exit = fadeOut(tween(200))) {
                    Box(Modifier.fillMaxSize().background(Ink.copy(alpha = .6f)))
                }
                TvRail(tab, top, onTab = { t -> stack.clear(); tab = t }, onDownloads = { if (top !is Screen.Downloads) stack.add(Screen.Downloads) },
                    onSettings = { if (top !is Screen.Settings) stack.add(Screen.Settings) }, open = railOpen, onOpen = { railOpen = it }, onRight = { wantPage++ })
                TvLogo()
            }
            if (!isTv) bar()
            if (!wide) Dock(if (top == null) tab else null, { t -> stack.clear(); tab = t }, Modifier.align(Alignment.BottomCenter))
            // Watch party invites from the people you're connected with.
            if (!splash) InviteBanner { t, s, e, room -> PlayerActivity.start(context, t, s, e, party = room) }

            if (splash) Splash { splash = false } else Greeting()
        }
    }
}
