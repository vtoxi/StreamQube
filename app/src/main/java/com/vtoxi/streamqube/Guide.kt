package com.vtoxi.streamqube

import android.content.Context
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.GZIPInputStream

data class Programme(val start: Long, val stop: Long, val title: String)

/** XMLTV times look like "20261210183000 +0500". */
fun parseXmltvTime(text: String): Long? = runCatching {
    val trimmed = text.trim()
    val format = if (trimmed.length > 14) "yyyyMMddHHmmss Z" else "yyyyMMddHHmmss"
    SimpleDateFormat(format, Locale.US).parse(trimmed)!!.time
}.getOrNull()

/** Matches iptv-org ids such as "GeoNews.pk@SD" with guide ids such as "GeoNews.pk". */
fun guideKey(id: String): String = id.substringBefore('@').trim().lowercase()

/**
 * TV guide (EPG) from XMLTV files: addresses the user adds, plus any a playlist names in its header.
 * Only what is on now and over the next hours is kept in memory.
 */
object Guide {
    private const val KEEP_HOURS = 8
    private const val MAX_BYTES = 300L * 1024 * 1024

    @Volatile private var programmes: Map<String, List<Programme>> = emptyMap()
    @Volatile private var loadedAt = 0L
    @Volatile var loading = false
        private set

    private fun prefs(context: Context) = context.getSharedPreferences("prism", Context.MODE_PRIVATE)

    fun addresses(context: Context): List<String> =
        prefs(context).getStringSet("guides", emptySet()).orEmpty().sorted()

    fun setAddresses(context: Context, list: Collection<String>) {
        prefs(context).edit().putStringSet("guides", list.toSet()).apply()
        loadedAt = 0
    }

    fun add(context: Context, address: String) = setAddresses(context, addresses(context) + address)

    /** "Now: News at Six · Next: Weather" for a channel, or null when the guide has nothing. */
    fun nowNext(tvgId: String): String? {
        if (tvgId.isEmpty()) return null
        val list = programmes[guideKey(tvgId)] ?: return null
        val now = System.currentTimeMillis()
        val current = list.firstOrNull { it.start <= now && it.stop > now }
        val next = list.firstOrNull { it.start >= (current?.stop ?: now) }
        return listOfNotNull(current?.let { "Now: ${it.title}" }, next?.let { "Next: ${it.title}" })
            .joinToString(" · ").ifEmpty { null }
    }

    fun schedule(tvgId: String): List<Programme> = programmes[guideKey(tvgId)].orEmpty()

    /** Downloads (at most every 6 hours) and reads every guide. Call off the main thread. */
    @Synchronized
    fun refresh(context: Context, force: Boolean = false) {
        val sources = addresses(context)
        if (sources.isEmpty()) {
            programmes = emptyMap()
            return
        }
        if (!force && System.currentTimeMillis() - loadedAt < 30 * 60 * 1000L && programmes.isNotEmpty()) return
        loading = true
        try {
            val merged = HashMap<String, MutableList<Programme>>()
            for (address in sources) {
                val cache = File(context.cacheDir, "guide-${address.hashCode()}.xml")
                runCatching {
                    val stale = !cache.exists() || System.currentTimeMillis() - cache.lastModified() > 6 * 60 * 60 * 1000L
                    if (stale || force) download(address, cache)
                }
                if (!cache.exists()) continue
                runCatching { cache.inputStream().use { read(unpack(it), merged) } }
            }
            programmes = merged.mapValues { (_, list) -> list.sortedBy { it.start } }
            loadedAt = System.currentTimeMillis()
        } finally {
            loading = false
        }
    }

    private fun download(address: String, target: File) {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 60_000
        connection.setRequestProperty("User-Agent", "prism")
        try {
            check(connection.responseCode == 200) { "Guide server answered ${connection.responseCode}" }
            val temp = File(target.parentFile, target.name + ".part")
            connection.inputStream.use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        check(total <= MAX_BYTES) { "Guide is too large" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            check(temp.renameTo(target) || run { target.delete(); temp.renameTo(target) })
        } finally {
            connection.disconnect()
        }
    }

    /** Guides are often gzipped whatever their name says, so the first bytes decide. */
    private fun unpack(input: InputStream): InputStream {
        val buffered = BufferedInputStream(input, 64 * 1024)
        buffered.mark(2)
        val gzip = buffered.read() == 0x1f && buffered.read() == 0x8b
        buffered.reset()
        return if (gzip) GZIPInputStream(buffered, 64 * 1024) else buffered
    }

    private fun read(input: InputStream, into: MutableMap<String, MutableList<Programme>>) {
        val now = System.currentTimeMillis()
        val until = now + KEEP_HOURS * 60 * 60 * 1000L
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, null)
        var channel: String? = null
        var start = 0L
        var stop = 0L
        var inTitle = false
        var title: String? = null
        while (true) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> return
                XmlPullParser.START_TAG -> when (parser.name) {
                    "programme" -> {
                        channel = parser.getAttributeValue(null, "channel")
                        start = parseXmltvTime(parser.getAttributeValue(null, "start").orEmpty()) ?: 0
                        stop = parseXmltvTime(parser.getAttributeValue(null, "stop").orEmpty()) ?: start
                        title = null
                    }
                    "title" -> inTitle = channel != null && title == null
                }
                XmlPullParser.TEXT -> if (inTitle) title = parser.text.trim()
                XmlPullParser.END_TAG -> when (parser.name) {
                    "title" -> inTitle = false
                    "programme" -> {
                        val id = channel
                        val name = title
                        if (id != null && name != null && stop > now && start < until) {
                            into.getOrPut(guideKey(id)) { mutableListOf() }.add(Programme(start, stop, name))
                        }
                        channel = null
                    }
                }
            }
        }
    }
}
