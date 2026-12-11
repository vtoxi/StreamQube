package com.vtoxi.streamqube

import androidx.media3.common.MimeTypes
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Station(
    val name: String, val url: String, val details: String = "", val country: String = "", val logo: String = "",
    val tvgId: String = "",
)

private val STREAM_URL = Regex("""(?i)^(https?|rtsp|rtsps|rtmp|rtmps)://\S+$""")

fun isStreamUrl(text: String): Boolean = STREAM_URL.matches(text)

/** Reads an IPTV or radio .m3u playlist: "#EXTINF:-1 group-title="News",Name" followed by the address. */
fun parseM3u(text: String): List<Station> {
    val found = mutableListOf<Station>()
    var name: String? = null
    var group = ""
    var country = ""
    var logo = ""
    var tvgId = ""
    text.lineSequence().map { it.trim().removePrefix("﻿") }.forEach { line ->
        when {
            line.startsWith("#EXTINF") -> {
                group = Regex("group-title=\"([^\"]*)\"").find(line)?.groupValues?.get(1).orEmpty()
                logo = Regex("tvg-logo=\"([^\"]*)\"").find(line)?.groupValues?.get(1).orEmpty()
                tvgId = Regex("tvg-id=\"([^\"]*)\"").find(line)?.groupValues?.get(1).orEmpty()
                // tvg-id looks like "ChannelName.pk@SD"
                country = Regex("tvg-id=\"[^\"]*\\.([a-z]{2})(?:@[^\"]*)?\"").find(line)?.groupValues?.get(1).orEmpty()
                // the name follows the first comma that is outside quoted attributes
                var quoted = false
                val comma = line.indices.firstOrNull {
                    if (line[it] == '"') quoted = !quoted
                    line[it] == ',' && !quoted
                }
                name = comma?.let { line.substring(it + 1).trim() }
            }
            line.isEmpty() || line.startsWith("#") -> Unit
            isStreamUrl(line) -> {
                found += Station(name?.ifEmpty { null } ?: line.substringAfterLast('/'), line, group, country, logo, tvgId)
                name = null
                tvgId = ""
                group = ""
                country = ""
                logo = ""
            }
        }
    }
    return found
}

/** Small saved lists: recent links, playlists and favourite radio stations. */
object Saved {
    private fun prefs(context: Context) = context.getSharedPreferences("streams", Context.MODE_PRIVATE)

    fun list(context: Context, key: String): List<Station> {
        val array = JSONArray(prefs(context).getString(key, "[]"))
        return List(array.length()) {
            val item = array.getJSONObject(it)
            Station(
                item.getString("name"), item.getString("url"), item.optString("details"), logo = item.optString("logo"),
                tvgId = item.optString("tvg")
            )
        }
    }

    fun add(context: Context, key: String, station: Station) =
        save(context, key, listOf(station) + list(context, key).filter { it.url != station.url })

    fun remove(context: Context, key: String, url: String) = save(context, key, list(context, key).filter { it.url != url })

    private fun save(context: Context, key: String, stations: List<Station>) {
        val array = JSONArray()
        stations.take(500).forEach { array.put(JSONObject().put("name", it.name).put("url", it.url).put("details", it.details).put("logo", it.logo).put("tvg", it.tvgId)) }
        prefs(context).edit().putString(key, array.toString()).apply()
    }
}

/** Call off the main thread. Reads at most 20 MB so an endless stream cannot be mistaken for a playlist. */
fun fetchText(address: String): String {
    val connection = URL(address).openConnection() as HttpURLConnection
    connection.connectTimeout = 15_000
    connection.readTimeout = 30_000
    connection.setRequestProperty("User-Agent", "prism")
    try {
        check(connection.responseCode == 200) { "Server answered ${connection.responseCode}" }
        return connection.inputStream.use { it.readLimited() }
    } finally {
        connection.disconnect()
    }
}

fun java.io.InputStream.readLimited(limit: Int = 20 * 1024 * 1024): String {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val count = read(buffer)
        if (count < 0) return out.toString("UTF-8")
        check(out.size() + count <= limit) { "That is too large to be a playlist" }
        out.write(buffer, 0, count)
    }
}

/**
 * Stations from the free community directory radio-browser.info, most played first. Only the search
 * words and chosen filters are sent.
 */
fun searchRadio(words: String, country: String = "", tag: String = ""): List<Station> {
    fun part(name: String, value: String) = if (value.isEmpty()) "" else "&$name=${URLEncoder.encode(value, "UTF-8")}"
    val path = "/json/stations/search?limit=100&hidebroken=true&order=clickcount&reverse=true" +
        part("name", words) + part("countrycode", country.uppercase()) + part("tag", tag)
    var failure: Exception? = null
    for (host in listOf("de1", "de2", "fi1", "all")) {
        try {
            val array = JSONArray(fetchText("https://$host.api.radio-browser.info$path"))
            return List(array.length()) {
                val item = array.getJSONObject(it)
                val details = listOf(item.optString("country"), item.optString("tags").take(40))
                    .filter(String::isNotBlank).joinToString(" · ")
                Station(item.optString("name").trim(), item.optString("url_resolved"), details, logo = item.optString("favicon"))
            }.filter { isStreamUrl(it.url) }
        } catch (e: Exception) {
            failure = e
        }
    }
    throw failure ?: IllegalStateException("No radio server reachable")
}

/**
 * Publicly listed free channels collected by the iptv-org project. Kept for a day; an older copy is
 * used when the download fails. Call off the main thread.
 */
fun freeChannels(context: Context): List<Station> {
    val cache = java.io.File(context.filesDir, "iptv.m3u")
    val fresh = cache.exists() && System.currentTimeMillis() - cache.lastModified() < 24 * 60 * 60 * 1000
    if (!fresh) {
        runCatching { fetchText("https://iptv-org.github.io/iptv/index.m3u") }
            .onSuccess { if (parseM3u(it).isNotEmpty()) cache.writeText(it) }
            .onFailure { if (!cache.exists()) throw it }
    }
    return parseM3u(cache.readText()).filterNot { it.details.contains("XXX", ignoreCase = true) }
}

/** The TV guide address a playlist names in its first line (url-tvg or x-tvg-url), if any. */
fun guideAddress(m3u: String): String? {
    val header = m3u.lineSequence().firstOrNull { it.trim().startsWith("#EXTM3U") } ?: return null
    return Regex("""(?:url-tvg|x-tvg-url)="([^"]+)"""").find(header)?.groupValues?.get(1)
        ?.split(',')?.firstOrNull()?.trim()?.takeIf { it.startsWith("http") }
}

/** A Chromecast needs to be told the kind of media; this guesses it from the address. */
fun castMimeType(url: String): String {
    val path = url.substringBefore('?').lowercase()
    return when {
        ".m3u8" in url.lowercase() -> MimeTypes.APPLICATION_M3U8
        path.endsWith(".mpd") -> MimeTypes.APPLICATION_MPD
        path.endsWith(".mp3") -> MimeTypes.AUDIO_MPEG
        path.endsWith(".aac") -> MimeTypes.AUDIO_AAC
        path.endsWith(".m4a") -> MimeTypes.AUDIO_MP4
        path.endsWith(".ogg") || path.endsWith(".opus") -> MimeTypes.AUDIO_OGG
        path.endsWith(".webm") -> MimeTypes.VIDEO_WEBM
        else -> MimeTypes.VIDEO_MP4
    }
}
