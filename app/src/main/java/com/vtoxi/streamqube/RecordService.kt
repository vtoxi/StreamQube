package com.vtoxi.streamqube

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.app.Notification
import java.io.File

/**
 * Records a live TV or radio stream to a file while it plays (or in the background), until stopped.
 * The stream is copied as it arrives, without re-encoding, into Download/StreamQube/Recordings.
 */
class RecordService : Service() {
    private var process: Process? = null
    private var output: File? = null
    private var title = ""
    private var startedAt = 0L
    private val main = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            if (process == null) return
            getSystemService(NotificationManager::class.java).notify(3, ongoing())
            main.postDelayed(this, 5_000)
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopRecording()
            return START_NOT_STICKY
        }
        val url = intent?.getStringExtra("url")
        if (url == null || process != null) return START_NOT_STICKY
        title = intent.getStringExtra("title").orEmpty().ifEmpty { "Recording" }
        startedAt = System.currentTimeMillis()
        startForeground(3, ongoing())
        val out = File(cacheDir, "record-$startedAt.mkv")
        output = out
        recording = true
        Thread {
            val result = runCatching {
                // Matroska stays playable even when recording is stopped abruptly
                val started = Ffmpeg.command(
                    this, listOf("-user_agent", STREAM_AGENT, "-i", url, "-map", "0:v?", "-map", "0:a?", "-c", "copy", "-f", "matroska", out.path)
                ).start()
                process = started
                started.inputStream.bufferedReader().use { reader -> while (reader.readLine() != null) Unit }
                started.waitFor()
            }
            main.post { finish(result.exceptionOrNull()) }
        }.start()
        main.postDelayed(tick, 5_000)
        return START_NOT_STICKY
    }

    private fun stopRecording() {
        // ffmpeg closes the file properly on SIGTERM; finish() runs when it exits
        process?.destroy() ?: stopSelf()
    }

    private fun finish(error: Throwable?) {
        process = null
        recording = false
        val out = output
        val manager = getSystemService(NotificationManager::class.java)
        val name = renamed("x.mkv", "$title ${android.text.format.DateFormat.format("yyyy-MM-dd HH.mm", startedAt)}") ?: "Recording.mkv"
        val saved = out != null && out.length() > 50_000 && runCatching {
            out.inputStream().use { saveToDownloads(this, name, it, "Recordings") }
        }.isSuccess
        out?.delete()
        manager.notify(
            (startedAt % 100_000).toInt() + 100,
            if (saved) notification(this, "Recording saved", "$name in Download/StreamQube/Recordings")
            else notification(this, "Recording failed", error?.message ?: "Nothing was received from the stream")
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ongoing(): Notification {
        val stop = PendingIntent.getService(
            this, 3, Intent(this, RecordService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val size = output?.length() ?: 0
        val text = "${clock(System.currentTimeMillis() - startedAt)} · ${android.text.format.Formatter.formatShortFileSize(this, size)}"
        return Notification.Builder.recoverBuilder(this, notification(this, "Recording $title", text))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
        process?.destroy()
        super.onDestroy()
    }

    companion object {
        private const val ACTION_STOP = "com.vtoxi.streamqube.STOP_RECORDING"

        @Volatile var recording = false
            private set

        fun start(context: Context, url: String, title: String) = context.startForegroundService(
            Intent(context, RecordService::class.java).putExtra("url", url).putExtra("title", title)
        )

        fun stop(context: Context) =
            context.startService(Intent(context, RecordService::class.java).setAction(ACTION_STOP))
    }
}
