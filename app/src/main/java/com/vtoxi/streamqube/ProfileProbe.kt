package com.vtoxi.streamqube

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File

/** A quick look at a profile without downloading: its name, and how many posts when the site says. Call off the main thread. */
fun probeProfile(context: Context, url: String): Pair<String, Int?> {
    DownloadService.initEngine(context.applicationContext)
    val request = YoutubeDLRequest(url).apply {
        addOption("--flat-playlist")
        addOption("-J")
        addOption("--playlist-items", "1:5")
        addOption("--js-runtimes", "quickjs:${context.applicationInfo.nativeLibraryDir}/libqjs.so")
        val cookies = File(context.filesDir, "cookies.txt")
        if (cookies.exists()) addOption("--cookies", cookies.absolutePath)
    }
    val json = JSONObject(YoutubeDL.getInstance().execute(request).out)
    val name = listOf("uploader", "channel", "playlist_uploader", "title").map { json.optString(it) }.firstOrNull { it.isNotBlank() && it != "null" }.orEmpty()
    val count = json.optInt("playlist_count", -1).takeIf { it > 0 }
    return name to count
}
