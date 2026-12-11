package com.vtoxi.streamqube

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Compares yt-dlp's date versions, such as 2026.11.23 or 2026.11.23.1. */
fun compareVersions(a: String, b: String): Int {
    val x = a.split('.').map { it.toIntOrNull() ?: 0 }
    val y = b.split('.').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(x.size, y.size)) {
        val difference = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
        if (difference != 0) return difference
    }
    return 0
}

/** The checksum of [name] in a "hash  filename" list. */
fun checksumFor(sums: String, name: String): String? =
    sums.lineSequence().map { it.trim().split(Regex("\\s+")) }.firstOrNull { it.size == 2 && it[1] == name }?.get(0)

/** Reads and swaps the yt-dlp build the app runs, using only the official GitHub releases. */
object Engine {
    private const val RELEASES = "https://github.com/yt-dlp/yt-dlp/releases/download"

    /** Call off the main thread: the first run unpacks the engine. */
    fun current(context: Context): String {
        DownloadService.initEngine(context.applicationContext)
        return YoutubeDL.getInstance().version(context.applicationContext) ?: "bundled"
    }

    /** Newest first. */
    fun releases(): List<String> {
        val json = JSONArray(read("https://api.github.com/repos/yt-dlp/yt-dlp/releases?per_page=10").decodeToString())
        return List(json.length()) { json.getJSONObject(it).getString("tag_name") }
    }

    fun install(context: Context, version: String) {
        check(ENGINE_UPDATES) { "The engine is updated with the app" }
        require(version.matches(Regex("""[0-9.]+"""))) { "Unexpected version name" }
        DownloadService.initEngine(context.applicationContext)
        val bytes = read("$RELEASES/$version/yt-dlp")
        val expected = checksumFor(read("$RELEASES/$version/SHA2-256SUMS").decodeToString(), "yt-dlp")
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        check(expected != null && expected.equals(actual, ignoreCase = true)) { "Checksum did not match, nothing installed" }

        // where youtubedl-android keeps the engine and remembers its version
        val target = File(context.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp")
        check(target.exists()) { "Engine folder not found" }
        val temp = File(target.parentFile, "yt-dlp.new")
        temp.writeBytes(bytes)
        check(temp.renameTo(target)) { "Could not replace the engine" }
        context.getSharedPreferences("youtubedl-android", Context.MODE_PRIVATE).edit()
            .putString("dlpVersion", version).putString("dlpVersionName", "yt-dlp $version").apply()
    }

    /**
     * Installs the newest release by itself, at most every three days, when the user has not turned
     * this off. Sites change often and an old engine is the usual reason a download stops working.
     * Call off the main thread.
     */
    fun autoUpdate(context: Context) {
        if (!ENGINE_UPDATES || !Options.autoUpdate(context)) return
        val now = System.currentTimeMillis()
        if (now - Options.getLong(context, "engineChecked") < 3 * 24 * 60 * 60 * 1000L) return
        runCatching {
            val latest = releases().firstOrNull() ?: return
            Options.set(context, "engineChecked", now)
            val current = current(context)
            if (current != "bundled" && compareVersions(latest, current) <= 0) return
            if (DownloadService.busy) return
            install(context, latest)
        }
    }

    private fun read(url: String): ByteArray {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", "prism")
        try {
            check(connection.responseCode == 200) { "Server answered ${connection.responseCode}" }
            return connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }
}
