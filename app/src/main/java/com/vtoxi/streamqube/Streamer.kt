package com.vtoxi.streamqube

import android.content.Context
import android.net.Uri
import android.widget.Toast
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import kotlin.concurrent.thread

const val STREAM_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

data class Resolved(val title: String, val video: String, val audio: String?)

/**
 * Watch a YouTube (or other site) page in StreamQube's player without saving it: yt-dlp finds the
 * stream addresses and the player plays them directly, with background play and picture-in-picture.
 */
object Streamer {
    /** Call off the main thread; the first call unpacks the engine. */
    fun resolve(context: Context, url: String, quality: Int = savedQuality(context)): Resolved {
        DownloadService.initEngine(context.applicationContext)
        val height = if (quality == 0) 1080 else quality.coerceAtMost(1080)
        val request = YoutubeDLRequest(url).apply {
            addOption("--no-playlist")
            addOption("--js-runtimes", "quickjs:${context.applicationInfo.nativeLibraryDir}/libqjs.so")
            // H.264 + AAC in MP4 plays on every phone; a single combined file is the fallback
            addOption("-f", "bv*[vcodec^=avc1][height<=$height][ext=mp4]+ba[ext=m4a]/b[ext=mp4][vcodec!=none][acodec!=none]/b")
            val cookies = File(context.filesDir, "cookies.txt")
            if (cookies.exists()) addOption("--cookies", cookies.absolutePath)
        }
        val info = YoutubeDL.getInstance().getInfo(request)
        val title = info.title ?: url.substringAfter("://")
        val parts = info.requestedFormats.orEmpty()
        if (parts.size >= 2) {
            val video = parts.firstOrNull { it.vcodec != null && it.vcodec != "none" } ?: parts[0]
            val audio = parts.firstOrNull { it !== video && (it.acodec != null && it.acodec != "none") } ?: parts[1]
            return Resolved(title, video.url!!, audio.url)
        }
        val single = info.url ?: parts.firstOrNull()?.url ?: error("No playable stream at that link")
        return Resolved(title, single, null)
    }

    /** Resolves and opens the player, telling the user while it works. */
    fun watch(context: Context, url: String) {
        val app = context.applicationContext
        Toast.makeText(app, "Opening the stream…", Toast.LENGTH_SHORT).show()
        thread {
            val result = runCatching { resolve(app, url) }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                result.onSuccess { stream ->
                    val video = Uri.parse(stream.video)
                    PlayQueue.audio = stream.audio?.let { mapOf(stream.video to Uri.parse(it)) }.orEmpty()
                    // stream addresses expire within hours, so they are not kept in Recently played
                    PlayQueue.play(app, listOf(video to stream.title), 0, private = true)
                }.onFailure {
                    val message = it.message.orEmpty()
                    Toast.makeText(app, "Could not play: ${message.substring(message.indexOf("ERROR:").coerceAtLeast(0)).take(160)}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
