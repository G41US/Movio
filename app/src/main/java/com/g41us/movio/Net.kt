package com.g41us.movio

import android.content.Context
import org.chromium.net.CronetEngine
import org.chromium.net.CronetProvider

/** Chrome's network engine, from Google Play services (null until it's ready, or on devices without it: Movio then uses its usual one). */
object Net {
    @Volatile private var engine: CronetEngine? = null

    /** Call early (when the player opens): Google Play services makes the engine available in the background. */
    fun prepare(c: Context) {
        if (engine != null) return
        runCatching { com.google.android.gms.net.CronetProviderInstaller.installProvider(c.applicationContext) }
    }

    fun cronet(c: Context): CronetEngine? {
        engine?.let { return it }
        synchronized(this) {
            engine?.let { return it }
            // The real Chrome engine only (not the plain-Java fallback, which would connect like any other app).
            val provider = runCatching { CronetProvider.getAllProviders(c.applicationContext) }.getOrNull()
                ?.firstOrNull { it.isEnabled && it.name != CronetProvider.PROVIDER_NAME_FALLBACK } ?: return null
            engine = runCatching { provider.createBuilder().enableHttp2(true).enableQuic(true).enableBrotli(true).build() }.getOrNull()
            return engine
        }
    }
}
