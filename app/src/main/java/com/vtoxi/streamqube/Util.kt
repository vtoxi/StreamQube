package com.vtoxi.streamqube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.InputStream

private val URL_REGEX = Regex("""https?://[^\s"'<>]+""")

/** Share text is usually "caption https://link", so pull out the first link. */
fun firstUrl(text: CharSequence?): String? =
    text?.let { URL_REGEX.find(it)?.value?.trimEnd('.', ',', ')', '!') }

/** WebView "a=1; b=2" cookie header to Netscape cookies.txt lines, which yt-dlp reads. */
fun netscapeCookies(domain: String, header: String): String =
    header.split(';').mapNotNull {
        val name = it.substringBefore('=').trim()
        if (name.isEmpty() || '=' !in it) null
        else ".$domain\tTRUE\t/\tTRUE\t2147483647\t$name\t${it.substringAfter('=').trim()}\n"
    }.joinToString("")

/** Copies a stream into a folder under the public Download/StreamQube. */
fun saveToDownloads(context: Context, name: String, input: InputStream, folder: String): Uri {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.').lowercase())
            ?.let { put(MediaStore.Downloads.MIME_TYPE, it) }
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/StreamQube/" + folder)
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Cannot create $name")
    try {
        resolver.openOutputStream(uri)!!.use { input.copyTo(it) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        return uri
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
}

fun notification(context: Context, title: String, text: String, progress: Int? = null): Notification {
    context.getSystemService(NotificationManager::class.java)
        .createNotificationChannel(NotificationChannel("prism", "StreamQube", NotificationManager.IMPORTANCE_LOW))
    return Notification.Builder(context, "prism")
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .apply { if (progress != null) setProgress(100, progress, progress < 0) }
        .build()
}

/** True when a yt-dlp error means a signed-in session would help (there is no YouTube sign-in). */
fun needsSignIn(error: String): Boolean =
    "[youtube]" !in error && listOf("available to everyone", "login required", "logged-in", "Use --cookies")
        .any { error.contains(it, ignoreCase = true) }

// the cookie each site only sets once a user is signed in
private val SESSION_COOKIES = mapOf(
    "Instagram" to ("instagram.com" to "sessionid"),
    "Facebook" to ("facebook.com" to "c_user"),
    "TikTok" to ("tiktok.com" to "sessionid"),
    "X" to ("x.com" to "auth_token"),
    "VK" to ("vk.com" to "remixsid"),
    "Reddit" to ("reddit.com" to "reddit_session"),
    "Pinterest" to ("pinterest.com" to "_auth"),
    "Vimeo" to ("vimeo.com" to "vimeo"),
    "Twitch" to ("twitch.tv" to "auth-token"),
    "LinkedIn" to ("linkedin.com" to "li_at"),
)

/** Names of the sites that have a session in a Netscape cookies.txt. */
fun signedIn(cookies: String): List<String> {
    val found = cookies.lineSequence().map { it.split('\t') }.filter { it.size == 7 && it[6].isNotEmpty() && !(it[5] == "_auth" && it[6] == "0") }
        .map { it[0].removePrefix(".") to it[5] }.toSet()
    return SESSION_COOKIES.filterValues { it in found }.keys.toList()
}

/** New file name for a rename: no path characters, original extension kept. Null if nothing usable. */
fun renamed(old: String, input: String): String? {
    val extension = if ('.' in old) "." + old.substringAfterLast('.') else ""
    val base = input.trim().let { if (it.endsWith(extension, ignoreCase = true)) it.dropLast(extension.length) else it }
        .replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").trim().trimStart('.')
    return if (base.isEmpty()) null else base + extension
}

/** What kind of content a link is, as the folder it is saved under. */
fun category(url: String, audio: Boolean): String {
    val address = url.substringAfter("://").substringBefore('?').lowercase()
    val host = address.substringBefore('/')
    val path = "/" + address.substringAfter('/', "")
    return when {
        audio -> "Audio"
        "/stories/" in path || path.startsWith("/s/") && "instagram" in host -> "Stories"
        "/reel/" in path || "/reels/" in path || "/shorts/" in path || "/share/r/" in path -> "Reels"
        "instagram" in host && ("/p/" in path || "/share/p/" in path) -> "Posts"
        else -> "Videos"
    }
}

private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

/** Cover images saved next to a video of the same name; only images standing alone are real photos. */
fun coverImages(names: List<String>): Set<String> {
    fun isImage(name: String) = name.substringAfterLast('.').lowercase() in IMAGE_EXTENSIONS
    val others = names.filterNot(::isImage).map { it.substringBeforeLast('.') }.toSet()
    return names.filter { isImage(it) && it.substringBeforeLast('.') in others }.toSet()
}

/** Instagram titles everything "Video by x", photos and stories included; name it for what it is. */
fun typedName(name: String, category: String): String {
    val type = when (category) {
        "Stories" -> "Story"
        "Reels" -> "Reel"
        "Posts" -> "Post"
        else -> return name
    }
    return name.replaceFirst(Regex("""^(\d+ )?(Video|Story) by """), "$1$type by ")
}

/** True when every yt-dlp error is just "this item is a photo, not a video". */
fun onlyPhotoErrors(message: String): Boolean {
    val errors = message.lineSequence().filter { it.startsWith("ERROR:") }.toList()
    return errors.isNotEmpty() && errors.all { "No video formats found" in it }
}

// the "Copy link" button and its confirmation in the languages social apps use most
private val COPY_LINK = Regex(
    listOf(
        "copy (the )?(link|url)", "link copied", "copied to (the )?clipboard",
        "copiar (el |o )?(enlace|link|vínculo)", "(enlace|link|vínculo) copiado", // Spanish, Portuguese
        "copier (le )?lien", "lien copié", "link kopieren", "link kopiert", "copia (il )?link", "link copiato",
        "bağlantıyı kopyala", "bağlantı kopyalandı", "salin tautan", "tautan disalin", "salin link",
        "копировать ссылку", "ссылка скопирована", "скопировать ссылку", "kopiuj link", "skopiowano link",
        "نسخ الرابط", "تم نسخ الرابط", "لنک کاپی", "لنک کاپی ہو گیا", "کپی لینک",
        "लिंक कॉपी", "लिंक कॉपी किया", "লিংক কপি", "লিঙ্ক কপি",
        "sao chép liên kết", "คัดลอกลิงก์", "링크 복사", "复制链接", "複製連結", "リンクをコピー",
    ).joinToString("|"),
    RegexOption.IGNORE_CASE
)

/** True when a tapped control or toast says a link was copied. Long text is a post, not a button. */
fun isCopyLink(texts: List<CharSequence>): Boolean = texts.any { it.length <= 60 && COPY_LINK.containsMatchIn(it) }

private val PLAYABLE = Regex("""(?i)^(rtsp|rtsps|rtmp|rtmps)://|\.(m3u8|mpd|mp4|mkv|webm|mp3|aac|m4a|ogg|flac|ts)(\?|$)""")

/** A link the player can open directly, as opposed to a web page that needs downloading. */
fun looksPlayable(url: String): Boolean = PLAYABLE.containsMatchIn(url)

/** Whether a MediaStore folder holds files this app saved, under its present or former name. */
fun isAppFolder(path: String): Boolean =
    listOf("Download/StreamQube", "Download/Prism").any { path == it || path.startsWith("$it/") }
