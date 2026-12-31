package com.g41us.movio

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class YoutubeMovieActivity : ComponentActivity() {
    private var browser: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val videoId = intent.getStringExtra("video")
        if (videoId == null || !videoId.matches(Regex("[A-Za-z0-9_-]{11}"))) {
            finish()
            return
        }
        val view = runCatching { WebView(this) }.getOrNull()
        if (view == null) {
            Toast.makeText(this, "Install or enable Android System WebView to watch YouTube.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        browser = view
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        setContentView(view)
        view.setBackgroundColor(android.graphics.Color.BLACK)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
        }
        val html = assets.open("nollywood.html").bufferedReader().use { it.readText() }
        fun loadMovie() = view.loadDataWithBaseURL("https://$packageName/", html.replace("__VIDEO__", videoId)
            .replace("__TITLE__", org.json.JSONObject.quote(intent.getStringExtra("title") ?: "")), "text/html", "UTF-8", null)
        retry = { loadMovie() }
        view.webViewClient = object : WebViewClient() {
            private fun external(url: Uri): Boolean {
                if (url.scheme == "movio-back") {
                    finish()
                    return true
                }
                if (url.scheme == "movio-retry") {
                    loadMovie()
                    return true
                }
                if (url.scheme == "https" && (url.host == "youtube.com" || url.host?.endsWith(".youtube.com") == true)) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, url)) }.onFailure {
                        Toast.makeText(this@YoutubeMovieActivity, "No YouTube app or browser available", Toast.LENGTH_SHORT).show()
                    }
                }
                return true
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.isForMainFrame && (!request.hasGesture() || external(request.url))

            @Deprecated("Android 6")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                if (url.startsWith("https://www.youtube.com/embed/")) false else external(Uri.parse(url))
        }
        loadMovie()
        view.requestFocus()
    }

    private var retry: (() -> Unit)? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val command = when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY -> "play"
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "pause"
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "toggle"
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> "ok"
            KeyEvent.KEYCODE_DPAD_LEFT -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            KeyEvent.KEYCODE_MEDIA_REWIND -> "back"
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "forward"
            KeyEvent.KEYCODE_BACK -> {
                // The controls hide first; a second Back leaves.
                if (event.action == KeyEvent.ACTION_UP) browser?.evaluateJavascript("window.back ? back() : 'leave'") {
                    if (it != "\"hid\"" && !isFinishing) finish()
                } ?: finish()
                return true
            }
            else -> return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
            browser?.evaluateJavascript("window.remote && remote('$command')") { result ->
                if (!isFinishing && !isDestroyed) when (result) {
                    "\"retry\"" -> retry?.invoke()
                    "\"external\"" -> {
                        val id = intent.getStringExtra("video")
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$id"))) }
                            .onFailure { Toast.makeText(this, "No YouTube app or browser available", Toast.LENGTH_SHORT).show() }
                    }
                    else -> Unit
                }
            }
        return true
    }

    private val progress = object : Runnable {
        override fun run() {
            val view = browser ?: return
            val id = intent.getStringExtra("video") ?: return
            view.evaluateJavascript("window.movioPosition ? movioPosition() : -1") { raw ->
                val seconds = raw.toIntOrNull() ?: -1
                if (seconds >= 0) nigeriaPrefs(this@YoutubeMovieActivity).edit()
                    .putLong("seen-" + id, System.currentTimeMillis()).putInt("pos-" + id, seconds).apply()
            }
            view.postDelayed(this, 4000)
        }
    }

    override fun onPause() {
        browser?.removeCallbacks(progress)
        browser?.evaluateJavascript("window.remote && remote('pause')", null)
        browser?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        browser?.onResume()
        browser?.postDelayed(progress, 1000)
    }

    override fun onDestroy() {
        browser?.let {
            (it.parent as? android.view.ViewGroup)?.removeView(it)
            it.destroy()
        }
        retry = null
        browser = null
        super.onDestroy()
    }
}
