package com.g41us.movio

import java.net.CookieHandler
import java.net.URI

/** Lets Movio's player (HttpURLConnection) use the same cookies as the source page's web view, both ways. */
class WebCookies : CookieHandler() {
    private val jar get() = android.webkit.CookieManager.getInstance()

    override fun get(uri: URI, requestHeaders: MutableMap<String, MutableList<String>>): MutableMap<String, MutableList<String>> {
        val c = runCatching { jar.getCookie(uri.toString()) }.getOrNull()
        return if (c.isNullOrBlank()) mutableMapOf() else mutableMapOf("Cookie" to mutableListOf(c))
    }

    override fun put(uri: URI, responseHeaders: MutableMap<String, MutableList<String>>) {
        responseHeaders.forEach { (k, v) -> if (k != null && k.equals("Set-Cookie", true)) v.forEach { runCatching { jar.setCookie(uri.toString(), it) } } }
    }
}
