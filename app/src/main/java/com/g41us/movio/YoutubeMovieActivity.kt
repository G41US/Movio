package com.g41us.movio

import android.annotation.SuppressLint
import android.net.Uri
import android.view.KeyEvent
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast

internal class NollywoodPlayer(private val host: PlayerActivity, private val videoId: String) {
    private var browser: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    fun open() {
        if (!videoId.matches(Regex("[A-Za-z0-9_-]{11}"))) {
            host.finish()
            return
        }
        val view = runCatching { WebView(host) }.getOrNull()
        if (view == null) {
            Toast.makeText(host, "Enable Android System WebView to play this movie.", Toast.LENGTH_LONG).show()
            host.finish()
            return
        }
        browser = view
        host.setContentView(view)
        view.setBackgroundColor(android.graphics.Color.BLACK)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
        }
        val html = host.assets.open("nollywood.html").bufferedReader().use { it.readText() }
        fun loadMovie() = view.loadDataWithBaseURL("https://${host.packageName}/", html.replace("__VIDEO__", videoId), "text/html", "UTF-8", null)
        retry = { loadMovie() }
        view.webViewClient = object : WebViewClient() {
            private fun intercept(url: Uri): Boolean {
                if (url.scheme == "movio-retry") loadMovie()
                return true
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.isForMainFrame && (!request.hasGesture() || intercept(request.url))

            @Deprecated("Android 6")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                if (url.startsWith("https://www.youtube.com/embed/")) false else intercept(Uri.parse(url))
        }
        loadMovie()
        view.requestFocus()
    }

    private var retry: (() -> Unit)? = null

    fun handleKey(event: KeyEvent): Boolean {
        val command = when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY -> "play"
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "pause"
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> "toggle"
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> "back"
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "forward"
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
            browser?.evaluateJavascript("window.remote && remote('$command')") { result ->
                if (!host.isFinishing && !host.isDestroyed && result == "\"retry\"") retry?.invoke()
            }
        return true
    }

    private val progress = object : Runnable {
        override fun run() {
            val view = browser ?: return
            val id = videoId
            view.evaluateJavascript("window.movioPosition ? movioPosition() : -1") { raw ->
                val seconds = raw.toIntOrNull() ?: -1
                if (seconds >= 0) nigeriaPrefs(host).edit()
                    .putLong("seen-" + id, System.currentTimeMillis()).putInt("pos-" + id, seconds).apply()
            }
            view.postDelayed(this, 4000)
        }
    }

    fun onPause() {
        browser?.removeCallbacks(progress)
        browser?.evaluateJavascript("window.remote && remote('pause')", null)
        browser?.onPause()
    }

    fun onResume() {
        browser?.onResume()
        browser?.postDelayed(progress, 1000)
    }

    fun release() {
        browser?.let {
            (it.parent as? android.view.ViewGroup)?.removeView(it)
            it.destroy()
        }
        retry = null
        browser = null
    }
}
