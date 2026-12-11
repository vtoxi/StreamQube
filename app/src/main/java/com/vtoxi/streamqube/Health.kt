package com.vtoxi.streamqube

import android.content.Context
import android.net.ConnectivityManager
import java.net.HttpURLConnection
import java.net.URL

/** Remembers which stream addresses played and which failed on this phone. */
object Health {
    private fun prefs(context: Context) = context.getSharedPreferences("health", Context.MODE_PRIVATE)

    private fun set(context: Context, key: String): Set<String> = prefs(context).getStringSet(key, emptySet()).orEmpty()

    fun working(context: Context): Set<String> = set(context, "ok")

    fun broken(context: Context): Set<String> = set(context, "bad")

    /** true works, false does not, null forgets. */
    @Synchronized
    fun mark(context: Context, url: String, works: Boolean?) {
        val ok = working(context).toMutableSet().apply { remove(url) }
        val bad = broken(context).toMutableSet().apply { remove(url) }
        if (works == true) ok.add(url)
        if (works == false) bad.add(url)
        prefs(context).edit().putStringSet("ok", ok).putStringSet("bad", bad).apply()
    }

    /** Without a network every channel fails, so nothing should be marked then. */
    fun online(context: Context): Boolean = context.getSystemService(ConnectivityManager::class.java).activeNetwork != null

    /**
     * Whether a web stream answers. This does not prove it will play. Null when it cannot be told this
     * way (rtsp, rtmp). Call off the main thread.
     */
    fun reachable(url: String): Boolean? {
        if (!url.startsWith("http")) return null
        return runCatching {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 7_000
            connection.readTimeout = 7_000
            try {
                connection.responseCode in 200..299 && connection.inputStream.use { it.read() >= 0 }
            } finally {
                connection.disconnect()
            }
        }.getOrDefault(false)
    }
}
