package com.vtoxi.streamqube

import android.content.Context
import java.io.File

/** "00:01:23.45" from ffmpeg's progress lines, in milliseconds. */
fun ffmpegTime(line: String): Long? {
    val match = Regex("""time=(\d+):(\d{2}):(\d{2})(?:\.(\d+))?""").find(line) ?: return null
    val (h, m, s) = match.destructured
    val fraction = match.groupValues[4].padEnd(3, '0').take(3).toLongOrNull() ?: 0
    return ((h.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + fraction
}

/** "1:23" or "83" or "1:02:03" typed by the user, in milliseconds; null if it is not a time. */
fun parseClock(text: String): Long? {
    val parts = text.trim().split(':')
    if (parts.isEmpty() || parts.size > 3) return null
    val numbers = parts.map { it.trim().toDoubleOrNull() ?: return null }
    return (numbers.fold(0.0) { total, part -> total * 60 + part } * 1000).toLong()
}

fun clock(ms: Long): String {
    val seconds = ms / 1000
    return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    else "%d:%02d".format(seconds / 60, seconds % 60)
}

/**
 * Runs the ffmpeg that ships with the download engine, for editing and recording. The binary lives
 * in the app's native library folder; its libraries are unpacked by the engine on first use.
 */
object Ffmpeg {
    fun command(context: Context, args: List<String>): ProcessBuilder {
        DownloadService.initEngine(context.applicationContext)
        val packages = File(context.noBackupFilesDir, "youtubedl-android/packages")
        val binary = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        return ProcessBuilder(listOf(binary.absolutePath, "-hide_banner", "-y") + args).apply {
            environment()["LD_LIBRARY_PATH"] = listOf("python", "ffmpeg", "aria2c")
                .joinToString(":") { File(packages, "$it/usr/lib").absolutePath } + ":" + context.applicationInfo.nativeLibraryDir
            // https inputs (recording live TV) need the engine's certificate list
            environment()["SSL_CERT_FILE"] = File(packages, "python/usr/etc/tls/cert.pem").absolutePath
            redirectErrorStream(true)
        }
    }

    /**
     * Runs to the end, reporting progress (0-100, or -1 when the length is unknown).
     * [cancelled] is polled; returning true stops ffmpeg. Throws with ffmpeg's last lines on failure.
     */
    fun run(
        context: Context, args: List<String>, durationMs: Long, cancelled: () -> Boolean = { false },
        progress: (Int) -> Unit = {}
    ) {
        val process = command(context, args).start()
        val tail = ArrayDeque<String>()
        val watcher = Thread {
            while (true) {
                try {
                    Thread.sleep(300)
                } catch (e: InterruptedException) {
                    return@Thread
                }
                if (cancelled()) {
                    process.destroy()
                    return@Thread
                }
            }
        }.apply { isDaemon = true; start() }
        // ffmpeg separates progress updates with carriage returns
        process.inputStream.bufferedReader().use { reader ->
            val line = StringBuilder()
            while (true) {
                val c = reader.read()
                if (c < 0) break
                if (c == '\r'.code || c == '\n'.code) {
                    val text = line.toString()
                    line.clear()
                    if (text.isBlank()) continue
                    ffmpegTime(text)?.let { time ->
                        progress(if (durationMs > 0) (time * 100 / durationMs).toInt().coerceIn(0, 100) else -1)
                    }
                    tail.addLast(text)
                    if (tail.size > 6) tail.removeFirst()
                } else line.append(c.toChar())
            }
        }
        val code = process.waitFor()
        watcher.interrupt()
        check(!cancelled()) { "Cancelled" }
        check(code == 0) { "ffmpeg failed: " + tail.joinToString("\n").takeLast(300) }
    }

    /** Length of a media file, from ffmpeg's report; 0 if unknown. Call off the main thread. */
    fun duration(context: Context, path: String): Long {
        val process = command(context, listOf("-i", path)).start()
        val text = process.inputStream.bufferedReader().use { it.readText() }
        process.waitFor()
        val match = Regex("""Duration: (\d+):(\d{2}):(\d{2})\.(\d{2})""").find(text) ?: return 0
        val (h, m, s, cs) = match.destructured
        return ((h.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + cs.toLong() * 10
    }
}
