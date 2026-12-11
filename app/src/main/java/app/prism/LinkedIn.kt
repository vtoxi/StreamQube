package app.prism

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** What a LinkedIn post page holds: the best video file, and each photo at its largest size. */
data class LinkedInPost(val title: String, val video: String?, val images: List<String>)

private const val DESKTOP_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"

fun isLinkedIn(url: String): Boolean {
    val host = url.substringAfter("://").substringBefore('/').substringBefore('?').lowercase()
    return host == "lnkd.in" || host == "linkedin.com" || host.endsWith(".linkedin.com")
}

/** A photo or video file on LinkedIn's media servers, saved as it is. */
fun isLinkedInMedia(url: String): Boolean {
    val host = url.substringAfter("://").substringBefore('/').lowercase()
    return host.endsWith("licdn.com") && ("/dms/image/" in url || "/playlist/vid/" in url)
}

fun htmlUnescape(text: String): String = text
    .replace("&quot;", "\"").replace("&#34;", "\"").replace("&#39;", "'").replace("&#x27;", "'")
    .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

private val IMAGE_ADDRESS = Regex("""https://media\.licdn\.com/dms/image/[^"'\s<>\\]+""")
private val SHRINK = Regex("""feedshare-(?:shrink|image)_(\d+)""")
private val SOURCE = Regex("""\{[^{}]*\}""")

/** The media file's own id, the same at every size: /dms/image/v2/<id>/feedshare-shrink_800/… */
fun linkedInMediaId(address: String): String =
    address.substringBefore('?').substringAfter("/dms/image/", address.substringAfter("/vid/"))
        .split('/').firstOrNull { it.length >= 12 } ?: address.substringBefore('?').takeLast(16)

/** Reads a public LinkedIn post page. Post photos are "feedshare" images; avatars and covers are not. */
fun linkedInPost(page: String): LinkedInPost {
    val html = htmlUnescape(page)
    val title = Regex("""<meta[^>]+property="og:title"[^>]+content="([^"]*)"""").find(html)?.groupValues?.get(1)
        ?.substringBefore(" | LinkedIn")?.trim().orEmpty().ifEmpty { "LinkedIn post" }
    // <video data-sources='[{"src":"…","type":"video/mp4","data-bitrate":…}, …]'>
    val video = Regex("""data-sources="(\[.*?])"""").find(page)?.groupValues?.get(1)?.let(::htmlUnescape)
        ?.let { sources ->
            SOURCE.findAll(sources).mapNotNull { m ->
                val src = Regex(""""src"\s*:\s*"([^"]+)"""").find(m.value)?.groupValues?.get(1)?.replace("\\/", "/")
                val rate = Regex(""""data-bitrate"\s*:\s*"?(\d+)""").find(m.value)?.groupValues?.get(1)?.toLongOrNull() ?: 0
                src?.let { it to rate }
            }.maxByOrNull { it.second }?.first
        }
    // the same photo appears at several sizes; keep the largest of each, in page order
    val best = LinkedHashMap<String, Pair<String, Int>>()
    IMAGE_ADDRESS.findAll(html).map { it.value }.filter { "feedshare" in it }.forEach { address ->
        val id = linkedInMediaId(address)
        val size = SHRINK.find(address)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        if ((best[id]?.second ?: -1) < size) best[id] = address to size
    }
    return LinkedInPost(title, video, best.values.map { it.first })
}

/** Follows redirects by hand, so the LinkedIn sign-in only ever goes to linkedin.com (lnkd.in leads anywhere). */
private fun open(context: Context, address: String): HttpURLConnection {
    var target = URL(address)
    repeat(8) {
        val host = target.host.lowercase()
        val connection = (target.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", DESKTOP_AGENT)
            setRequestProperty("Accept-Language", "en")
        }
        if (target.protocol == "https" && (host == "linkedin.com" || host.endsWith(".linkedin.com"))) {
            linkedInCookie(context)?.let { connection.setRequestProperty("Cookie", it) }
        }
        if (connection.responseCode !in listOf(301, 302, 303, 307, 308)) return connection
        val next = connection.getHeaderField("Location")
        connection.disconnect()
        target = URL(target, next ?: error("LinkedIn sent a redirect without an address"))
    }
    error("Too many redirects")
}

/** The LinkedIn sign-in from Accounts, if any, as a Cookie header. */
private fun linkedInCookie(context: Context): String? {
    val file = File(context.filesDir, "cookies.txt")
    if (!file.exists()) return null
    return file.readLines().map { it.split('\t') }.filter { it.size == 7 && it[0].trimStart('.').endsWith("linkedin.com") }
        .joinToString("; ") { "${it[5]}=${it[6]}" }.ifEmpty { null }
}

private fun safeName(text: String) = text.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").take(60).trim()

/** Saves one LinkedIn media file into [dir]. */
fun fetchLinkedInMedia(context: Context, address: String, dir: File, name: String) {
    val connection = open(context, address)
    try {
        check(connection.responseCode in 200..299) { "LinkedIn refused the file (${connection.responseCode})" }
        val type = connection.contentType.orEmpty()
        val extension = when {
            "video" in type || "/playlist/vid/" in address -> "mp4"
            "png" in type -> "png"
            "gif" in type -> "gif"
            else -> "jpg"
        }
        connection.inputStream.use { input -> File(dir, "$name.$extension").outputStream().use { input.copyTo(it) } }
    } finally {
        connection.disconnect()
    }
}

/**
 * Downloads a LinkedIn post's video, or its photos, into [dir]. Returns false when the page shows
 * neither, so yt-dlp can try. Call off the main thread.
 */
fun downloadLinkedIn(context: Context, url: String, dir: File, update: (String, Int) -> Unit): Boolean {
    if (isLinkedInMedia(url)) {
        update("Saving LinkedIn file…", -1)
        val id = linkedInMediaId(url)
        fetchLinkedInMedia(context, url, dir, "LinkedIn ${safeName(id)}")
        return true
    }
    update("Reading LinkedIn post…", -1)
    val connection = open(context, url)
    val page = try {
        if (connection.responseCode !in 200..299) return false
        connection.inputStream.bufferedReader().use { it.readText() }
    } finally {
        connection.disconnect()
    }
    val post = linkedInPost(page)
    val id = Regex("""(\d{16,20})""").find(url)?.value ?: Regex("""(\d{16,20})""").find(page)?.value ?: "post"
    val base = "${safeName(post.title)} [$id]"
    when {
        post.video != null -> {
            update("Downloading LinkedIn video…", -1)
            fetchLinkedInMedia(context, post.video, dir, base)
        }
        post.images.isNotEmpty() -> post.images.forEachIndexed { i, image ->
            update("Saving photo ${i + 1} of ${post.images.size}…", (i * 100) / post.images.size)
            val name = if (post.images.size == 1) base else "%02d %s".format(i + 1, base)
            fetchLinkedInMedia(context, image, dir, name)
        }
        else -> return false
    }
    return true
}
