package com.vtoxi.streamqube

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.GZIPInputStream

/** Subtitles found on OpenSubtitles (no account or key needed) and kept beside the video they belong to. */
object Subtitles {
    data class Result(val label: String, val download: String, val fileName: String, val language: String, val format: String)

    /** OpenSubtitles' 3-letter codes, the languages offered first. */
    val LANGUAGES = linkedMapOf(
        "English" to "eng", "Urdu" to "urd", "Arabic" to "ara", "Hindi" to "hin", "Spanish" to "spa", "French" to "fre",
        "German" to "ger", "Portuguese" to "por", "Turkish" to "tur", "Indonesian" to "ind", "Italian" to "ita", "Russian" to "rus"
    )

    // ponytail: OpenSubtitles' public test agent; register a StreamQube agent with them if it starts refusing
    private const val AGENT = "TemporaryUserAgent"

    /** "Some.Movie.2019.1080p.mp4" -> "Some Movie 2019 1080p", a fair search for most files. */
    fun query(name: String) = name.substringBeforeLast('.').replace(Regex("[._\\[\\]()-]+"), " ").trim()

    fun search(query: String, language: String): List<Result> {
        val q = URLEncoder.encode(query.lowercase(), "UTF-8").replace("+", "%20")
        val json = JSONArray(get("https://rest.opensubtitles.org/search/query-$q/sublanguageid-$language").bufferedReader().readText())
        return (0 until json.length()).map { json.getJSONObject(it) }.map {
            val year = it.optString("MovieYear").takeIf { y -> y.isNotBlank() && y != "0" }?.let { y -> " ($y)" }.orEmpty()
            Result(
                "${it.optString("MovieName")}$year\n${it.optString("SubFileName")} · ${it.optString("LanguageName")} · ${it.optString("SubDownloadsCnt")} downloads",
                it.getString("SubDownloadLink"), it.optString("SubFileName"), it.optString("ISO639", language), it.optString("SubFormat", "srt")
            )
        }
    }

    private fun get(url: String) = (URL(url).openConnection() as HttpURLConnection).run {
        setRequestProperty("User-Agent", AGENT)
        connectTimeout = 15000
        readTimeout = 30000
        if (responseCode != 200) error("OpenSubtitles answered $responseCode")
        inputStream
    }

    private fun prefs(context: Context) = context.getSharedPreferences("subtitles", Context.MODE_PRIVATE)

    /** The subtitle files kept for a video, newest first. */
    fun forVideo(context: Context, video: Uri): List<Uri> =
        prefs(context).getString(video.toString(), null)?.split('\n')?.filter { it.isNotBlank() }?.map(Uri::parse).orEmpty()

    private fun remember(context: Context, video: Uri, list: List<Uri>) =
        prefs(context).edit().putString(video.toString(), list.joinToString("\n")).apply()

    fun name(context: Context, uri: Uri): String = runCatching {
        if (uri.scheme == "file") return uri.lastPathSegment.orEmpty()
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment.orEmpty()

    /** Downloads [result] and saves it as "<video name>.<language>.<format>" next to the video where Android allows. */
    fun download(context: Context, video: Uri, result: Result): Uri {
        val bytes = GZIPInputStream(get(result.download)).use { it.readBytes() }
        val base = name(context, video).substringBeforeLast('.').ifBlank { query(result.fileName) }
        val fileName = "$base.${result.language}.${result.format.ifBlank { "srt" }}"
        val saved = saveBeside(context, video, fileName, bytes)
        remember(context, video, listOf(saved) + forVideo(context, video).filter { it != saved })
        return saved
    }

    private fun saveBeside(context: Context, video: Uri, fileName: String, bytes: ByteArray): Uri {
        val resolver = context.contentResolver
        val columns = arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.RELATIVE_PATH)
        val (path, relative) = runCatching {
            resolver.query(video, columns, null, null, null)?.use { if (it.moveToFirst()) it.getString(0) to it.getString(1) else null }
        }.getOrNull() ?: (video.takeIf { it.scheme == "file" }?.path to null)
        // with all-files access, right beside the video file
        if (path != null && Storage.hasAccess(context)) runCatching {
            val file = File(File(path).parentFile, fileName)
            file.writeBytes(bytes)
            return Uri.fromFile(file)
        }
        // StreamQube's own downloads: the same Download folder, through MediaStore
        if (relative != null && relative.startsWith("Download")) runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.RELATIVE_PATH, relative)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
            resolver.openOutputStream(uri)!!.use { it.write(bytes) }
            return uri
        }
        // streams and folders the app may not write to
        val file = File(context.filesDir, "subtitles/${video.toString().hashCode()}/$fileName")
        file.parentFile!!.mkdirs()
        file.writeBytes(bytes)
        return Uri.fromFile(file)
    }

    fun delete(context: Context, video: Uri, subtitle: Uri) {
        runCatching { if (subtitle.scheme == "file") File(subtitle.path!!).delete() else context.contentResolver.delete(subtitle, null, null) }
        remember(context, video, forVideo(context, video).filter { it != subtitle })
    }
}
