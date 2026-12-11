package com.vtoxi.streamqube

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** One link in the download queue. Changed on the main thread only. */
class Job(val id: Int, val url: String, val audio: Boolean, val quality: Int, val profile: ProfileOptions? = null) {
    var text = "Waiting in the queue…"
    var percent = -1
    var running = false
}

/** Links still to download, kept on storage so that they resume after the app or phone restarts. */
object Queue {
    private fun prefs(context: Context) = context.getSharedPreferences("queue", Context.MODE_PRIVATE)
    private fun key(url: String, audio: Boolean) = "${if (audio) "a" else "v"}|$url"

    fun add(context: Context, url: String, audio: Boolean, quality: Int, profile: ProfileOptions? = null) = prefs(context).edit().apply {
        if (profile == null) putInt(key(url, audio), quality) else putString(key(url, audio), "$quality|${profile.encode()}")
    }.apply()
    fun remove(context: Context, url: String, audio: Boolean) = prefs(context).edit().remove(key(url, audio)).apply()

    class Pending(val url: String, val audio: Boolean, val quality: Int, val profile: ProfileOptions?)

    fun all(context: Context): List<Pending> = prefs(context).all.mapNotNull { (key, value) ->
        if (key.length < 3 || key[1] != '|') return@mapNotNull null
        when (value) {
            is Int -> Pending(key.substring(2), key[0] == 'a', value, null)
            is String -> Pending(key.substring(2), key[0] == 'a', value.substringBefore('|').toIntOrNull() ?: 1080, ProfileOptions.decode(value.substringAfter('|')))
            else -> null
        }
    }

    /** The folder a link downloads into. It stays while the link is unfinished, so a restart continues the partial files. */
    fun workDir(context: Context, url: String, audio: Boolean): File {
        val hash = java.security.MessageDigest.getInstance("SHA-1").digest(key(url, audio).toByteArray())
            .joinToString("") { "%02x".format(it) }.take(16)
        return File(context.filesDir, "downloads/$hash")
    }

    /** Starts unfinished downloads again; where Android does not allow that from the background, offers it in a notification. */
    fun resume(context: Context) {
        if (all(context).isEmpty() || !Options.getBoolean(context, "resume", true)) return
        val intent = Intent(context, DownloadService::class.java).setAction(DownloadService.ACTION_RESUME)
        if (runCatching { context.startForegroundService(intent) }.isSuccess) return
        val tap = PendingIntent.getForegroundService(context, 2, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val count = all(context).size
        context.getSystemService(NotificationManager::class.java).notify(
            2, Notification.Builder.recoverBuilder(context, notification(context, "Resume $count download${if (count == 1) "" else "s"}", "Tap to continue where they stopped"))
                .setContentIntent(tap).setAutoCancel(true).build()
        )
    }
}

/** After a restart, unfinished downloads are offered again. Android 15 does not let them start by themselves this early. */
class BootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED || Queue.all(context).isEmpty() || !Options.getBoolean(context, "resume", true)) return
        val start = Intent(context, DownloadService::class.java).setAction(DownloadService.ACTION_RESUME)
        val tap = PendingIntent.getForegroundService(context, 2, start, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val count = Queue.all(context).size
        context.getSystemService(NotificationManager::class.java).notify(
            2, Notification.Builder.recoverBuilder(context, notification(context, "Resume $count download${if (count == 1) "" else "s"}", "Tap to continue where they stopped"))
                .setContentIntent(tap).setAutoCancel(true).build()
        )
    }
}

class DownloadService : Service() {
    private var worker: ExecutorService? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            cancel(intent.getIntExtra("job", -1))
            if (jobs.isEmpty()) stopSelf()
            return START_NOT_STICKY
        }
        startForeground(1, summary())
        val url = intent?.getStringExtra("url")
        // no intent: Android restarted the service after stopping the app; ACTION_RESUME: a restart was asked for
        if (url == null) {
            if (intent == null || intent.action == ACTION_RESUME) {
                getSystemService(NotificationManager::class.java).cancel(2)
                Queue.all(this).forEach { enqueue(it.url, it.audio, it.quality, it.profile) }
            }
            if (jobs.isEmpty()) stopSelf()
            return if (jobs.isEmpty()) START_NOT_STICKY else START_STICKY
        }
        enqueue(url, intent.getBooleanExtra("audio", false), intent.getIntExtra("quality", 1080), ProfileOptions.decode(intent.getStringExtra("profile")))
        return START_STICKY
    }

    private fun enqueue(url: String, audio: Boolean, quality: Int, profile: ProfileOptions? = null) {
        // the same link already waiting or running is not queued twice
        if (jobs.any { it.url == url && it.audio == audio }) return
        Queue.add(this, url, audio, quality, profile)
        val job = Job(nextId++, url, audio, quality, profile)
        jobs += job
        changed()
        val pool = worker ?: Executors.newFixedThreadPool(Options.parallel(this)).also { worker = it }
        pool.execute {
            download(job)
            main.post {
                jobs.remove(job)
                changed()
                if (jobs.isEmpty()) {
                    worker?.shutdown()
                    worker = null
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    override fun onDestroy() {
        stopping = true
        worker?.shutdownNow()
        worker = null
        super.onDestroy()
    }

    private fun update(job: Job, text: String, percent: Int) = main.post {
        job.text = text
        job.percent = percent
        changed()
        if (jobs.contains(job)) getSystemService(NotificationManager::class.java).notify(job.id, ongoing(job))
    }

    /** Tells the screen, and keeps the foreground notification's count current. */
    private fun changed() {
        listener?.invoke()
        if (jobs.isNotEmpty()) getSystemService(NotificationManager::class.java).notify(1, summary())
    }

    private fun summary(): Notification {
        val running = jobs.count { it.running }
        val waiting = jobs.size - running
        val text = listOfNotNull(
            if (running > 0) "$running downloading" else null,
            if (waiting > 0) "$waiting waiting" else null,
        ).joinToString(" · ").ifEmpty { "Starting…" }
        return notification(this, "StreamQube downloads", text)
    }

    private fun meteredBlocked(): Boolean =
        Options.wifiOnly(this) && getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    private fun download(job: Job) {
        val manager = getSystemService(NotificationManager::class.java)
        val key = "job${job.id}"
        val dir = Queue.workDir(this, job.url, job.audio).apply { mkdirs() }
        var finished = true
        try {
            // Wi-Fi only: hold the job until an unmetered network is back
            while (meteredBlocked() && key !in cancelled) {
                update(job, "Waiting for Wi-Fi…", -1)
                Thread.sleep(5_000)
            }
            check(key !in cancelled) { "Cancelled" }
            main.post { job.running = true }
            update(job, "Preparing download…", -1)
            val (category, summary) = runDownload(this, job, dir, { text, percent -> update(job, text, percent) }) { key in cancelled }
            manager.notify(job.id, notification(this, "Saved to $category", summary))
        } catch (e: Exception) {
            if (key in cancelled) {
                manager.cancel(job.id)
            } else if (stopping) {
                // the app is being shut down: the job stays queued and continues later
                finished = false
            } else {
                val error = errorText(e.message ?: e.toString())
                Failures.add(this, Failure(job.url, job.audio, job.quality, error))
                manager.notify(job.id, notification(this, "Download failed", error))
            }
        } finally {
            val dropped = cancelled.remove(key)
            if (finished) {
                Queue.remove(this, job.url, job.audio)
                // a list where some items failed keeps its record of saved items, so Retry fetches only the rest
                if (!File(dir, ARCHIVE).exists() || dropped || Failures.list(this).none { it.url == job.url }) dir.deleteRecursively()
                else dir.listFiles()?.filter { it.name != ARCHIVE }?.forEach { it.deleteRecursively() }
            }
        }
    }

    private fun ongoing(job: Job): Notification {
        val cancel = PendingIntent.getService(
            this, job.id, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL).putExtra("job", job.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder.recoverBuilder(this, notification(this, "Downloading", job.text, job.percent))
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Cancel", cancel).build())
            .build()
    }

    @Volatile private var stopping = false

    companion object {
        private const val ACTION_CANCEL = "com.vtoxi.streamqube.CANCEL"
        const val ACTION_RESUME = "com.vtoxi.streamqube.RESUME"

        /** The queue, running first. Read and written on the main thread only. */
        val jobs = mutableListOf<Job>()
        var listener: (() -> Unit)? = null

        private val cancelled = ConcurrentHashMap.newKeySet<String>()
        // unique per job, so a later result does not overwrite an earlier one
        private var nextId = (System.currentTimeMillis() % 1_000_000).toInt() + 10

        val busy get() = jobs.any { it.running }

        /** Stops one job, running or waiting; the rest carry on. */
        fun cancel(id: Int) {
            val key = "job$id"
            cancelled.add(key)
            jobs.firstOrNull { it.id == id }?.let { Queue.remove(app ?: return@let, it.url, it.audio) }
            runCatching { YoutubeDL.getInstance().destroyProcessById(key) }
        }

        fun cancelAll() = jobs.forEach { cancel(it.id) }

        /** Unpacks Python, yt-dlp and ffmpeg on first run; call off the main thread. */
        private var app: Context? = null

        @Synchronized
        fun initEngine(context: Context) {
            app = context.applicationContext
            YoutubeDL.getInstance().init(context)
            FFmpeg.getInstance().init(context)
        }

        fun start(context: Context, url: String, audio: Boolean, quality: Int, profile: ProfileOptions? = null) {
            Queue.add(context, url, audio, quality, profile)
            context.startForegroundService(
                Intent(context, DownloadService::class.java)
                    .putExtra("url", url).putExtra("audio", audio).putExtra("quality", quality)
                    .apply { profile?.let { putExtra("profile", it.encode()) } }
            )
        }
    }
}

/** yt-dlp format sorting: up to 1080p prefers H.264 for every phone; higher needs VP9 or AV1. */
fun sortFor(quality: Int): String = when {
    quality == 0 -> "res,fps,vcodec:h264,acodec:aac"
    quality > 1080 -> "res:$quality,fps,acodec:aac"
    else -> "res:$quality,vcodec:h264,acodec:aac"
}

fun isYouTube(url: String): Boolean {
    val host = url.substringAfter("://").substringBefore('/').lowercase()
    return host.endsWith("youtube.com") || host == "youtu.be"
}

/** Errors after which files already downloaded are still worth saving. */
fun keepAfterError(url: String, message: String): Boolean =
    ("instagram.com" in url && onlyPhotoErrors(message)) ||
        message.lineSequence().filter { it.startsWith("ERROR:") }.toList().let { errors ->
            errors.isNotEmpty() && errors.all { "Postprocessing" in it || "thumbnail" in it.lowercase() || "subtitle" in it.lowercase() }
        }

/** yt-dlp's error, with what to do about it when that is known. */
fun errorText(message: String): String {
    val error = message.substring(message.indexOf("ERROR:").coerceAtLeast(0)).take(400)
    if ("not a bot" in error) {
        return "YouTube is blocking this connection. If a VPN is on, turn it off or exclude StreamQube from it, then retry.\n$error"
    }
    profileProblem(error)?.let { return "$it\n$error" }
    return if (needsSignIn(error)) "This post needs an account. Open StreamQube and sign in under Accounts.\n$error" else error
}

/** Items yt-dlp has finished, one path per line, and the record of saved items that lets a list resume. */
private const val FINISHED = "finished.txt"
const val ARCHIVE = "archive.txt"

private val ITEM = Regex("""Downloading (?:item|video) (\d+) of (\d+)""")
private val LIST = Regex("""\[download] Downloading playlist: (.+)""")

/**
 * Downloads one link into [dir] and saves the results under Download/StreamQube. Shared by the queue
 * and by followed channels. Returns the folder it was saved under and a summary. Call off the main thread.
 */
fun runDownload(
    context: Context, job: Job, dir: File, update: (String, Int) -> Unit, isCancelled: () -> Boolean
): Pair<String, String> {
    val key = "job${job.id}"
    DownloadService.initEngine(context.applicationContext)
    var shown = 0L
    var failure: Exception? = null
    var item = ""
    var list: String? = null
    var category = category(job.url, job.audio)
    val saved = mutableSetOf<String>()
    // a whole profile goes into <Platform>/<profile>/Videos and Images
    val profile = job.profile
    val platform = platformOf(job.url)
    var videos = 0
    var images = 0
    var stop: String? = null
    fun profileName() = profile?.name?.takeIf { it.isNotBlank() } ?: list ?: profileSlug(job.url)
    fun isImage(file: File) = file.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif", "heic")
    /** What the user chose to keep from a profile. */
    fun wanted(file: File) = profile == null || when (profile.kind) {
        ProfileOptions.VIDEOS -> !isImage(file)
        ProfileOptions.IMAGES -> isImage(file)
        else -> true
    }
    fun save(file: File, fallback: String) {
        val folder = if (profile != null) profileFolder(platform, profileName(), file.name) else fallback
        file.inputStream().use { saveToDownloads(context, typedName(file.name, category), it, folder) }
        if (isImage(file)) images++ else videos++
    }
    val lock = Any()

    /** Saves each item yt-dlp has finished, right away, so a long list shows up as it goes. */
    fun saveFinished() = synchronized(lock) {
        val finished = File(dir, FINISHED).takeIf { it.exists() }?.readLines().orEmpty()
        for (path in finished.map { it.trim() }.filter { it.isNotEmpty() && it !in saved }) {
            val file = File(path)
            if (!file.isFile) continue
            if (wanted(file)) save(file, list?.let { "$category/${renamed("", it) ?: key}" } ?: category)
            saved += path
            // its subtitles and cover were embedded; what is left of them is not needed
            dir.listFiles()?.filter { it.isFile && it.nameWithoutExtension.startsWith(file.nameWithoutExtension) }?.forEach { it.delete() }
            file.delete()
        }
    }

    // LinkedIn photo posts have nothing for yt-dlp, and its video links come in more shapes than yt-dlp knows
    val linkedIn = !job.audio && (isLinkedIn(job.url) || isLinkedInMedia(job.url))
    var directError: Exception? = null
    val direct = linkedIn && runCatching { downloadLinkedIn(context, job.url, dir, update) }
        .onFailure { e -> directError = e as? Exception; dir.listFiles()?.filter { it.name != ARCHIVE }?.forEach { it.delete() } }.getOrDefault(false)
    if (!direct) {
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val saver = Thread {
            while (running.get()) {
                runCatching { Thread.sleep(2_000); saveFinished() }
            }
        }.apply { isDaemon = true; start() }
        try {
            YoutubeDL.getInstance().execute(buildRequest(context, job, dir), key) { progress, _, line ->
                ITEM.find(line)?.let { item = "${if (profile != null) "Post" else "Video"} ${it.groupValues[1]} of ${it.groupValues[2]} · " }
                // a rate limit or a sign-in wall would fail every post that follows: stop, keeping what is saved
                if (profile != null && stop == null && line.startsWith("ERROR") && profileProblem(line)?.let { "limiting" in it || "signed in" in it } == true) {
                    stop = line
                    runCatching { YoutubeDL.getInstance().destroyProcessById(key) }
                }
                LIST.find(line)?.let { list = it.groupValues[1].trim() }
                val now = System.currentTimeMillis()
                if (now - shown > 500 && !isCancelled()) {
                    shown = now
                    val counts = if (profile != null) "$videos videos, $images images saved · " else ""
                    update(item + counts + line, progress.toInt())
                }
            }
        } catch (e: Exception) {
            // for a LinkedIn link yt-dlp cannot read either, the direct attempt's error says more
            failure = stop?.let { Exception(it) } ?: directError ?: e
        } finally {
            running.set(false)
            saver.interrupt()
            saver.join(5_000)
        }
    }
    check(!isCancelled()) { "Cancelled" }
    saveFinished()
    val all = dir.listFiles().orEmpty().filter {
        it.isFile && it.extension != "part" && it.extension != "ytdl" && it.name != FINISHED && it.name != ARCHIVE && ".temp." !in it.name
    }
    val covers = coverImages(all.map { it.name })
    val files = all.filter { it.name !in covers && it.extension.lowercase() !in DOWNLOAD_SIDE_FILES && wanted(it) }.sortedBy { it.name }
    val count = saved.size + files.size
    // a failed step after the download (cover, subtitles) still leaves a usable file; Instagram also
    // reports each photo of a post as an error. In a list, the items that did download are kept.
    failure?.let { if (count == 0 || saved.isEmpty() && !keepAfterError(job.url, it.message.orEmpty())) throw it }
    check(count > 0) { "Nothing downloadable at that link" }
    update("Saving…", -1)
    if (linkedIn && files.all { it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif") }) category = "Photos"
    // several items from one link stay together in their own folder
    val folder = list?.let { "$category/${renamed("", it) ?: key}" } ?: if (count == 1) category else {
        val title = typedName(files.first().name, category).substringBeforeLast(" [").replaceFirst(Regex("^\\d+ "), "")
        val id = job.url.substringBefore('?').trimEnd('/').substringAfterLast('/')
        "$category/${renamed("", "$title [$id]") ?: key}"
    }
    files.forEach { file -> save(file, folder) }
    val partly = failure != null && saved.isNotEmpty() && !keepAfterError(job.url, failure!!.message.orEmpty())
    if (partly) Failures.add(context, Failure(job.url, job.audio, job.quality, "Saved $count; some items could not be downloaded. Retry fetches only those.\n" + errorText(failure!!.message.orEmpty())))
    else Failures.remove(context, job.url)
    if (profile != null) return "$platform/${profileName()}" to "$videos videos, $images images${if (partly) "; some posts failed" else ""}"
    val summary = when {
        partly -> "$count saved, some failed"
        count == 1 -> typedName((files.firstOrNull() ?: File(saved.first())).name, category)
        else -> "$count items"
    }
    return category to summary
}

private val DOWNLOAD_SIDE_FILES = setOf("vtt", "srt", "ass", "json", "description", "webp")

/** A profile with "skip already downloaded" keeps one record per profile, so running it again only fetches new posts. */
fun archiveFor(context: Context, job: Job, dir: File): File =
    if (job.profile?.skipSaved == true) File(context.filesDir, "archives/${safeName(platformOf(job.url) + " " + profileSlug(job.url))}.txt").also { it.parentFile?.mkdirs() }
    else File(dir, ARCHIVE)

fun buildRequest(context: Context, job: Job, dir: File) = YoutubeDLRequest(job.url).apply {
    val playlist = Options.playlists(context)
    addOption("-o", "${dir.absolutePath}/%(playlist_index&{:02d} |)s%(title).60B [%(id)s].%(ext)s")
    addOption("--no-mtime")
    // each finished item is listed, so it can be saved at once; in a list, one failing item does not stop
    // the rest, and items already saved are skipped when the list continues after a restart
    addCommands(listOf("--print-to-file", "after_move:filepath", File(dir, FINISHED).absolutePath))
    addOption("--ignore-errors")
    addOption("--download-archive", archiveFor(context, job, dir).absolutePath)
    addOption(if (playlist || job.profile != null) "--yes-playlist" else "--no-playlist")
    // YouTube needs a JavaScript runtime; the library ships QuickJS
    addOption("--js-runtimes", "quickjs:${context.applicationInfo.nativeLibraryDir}/libqjs.so")
    val cookies = File(context.filesDir, "cookies.txt")
    if (cookies.exists()) addOption("--cookies", cookies.absolutePath)
    addOption("--embed-metadata")
    val youtube = isYouTube(job.url)
    if (youtube && Options.sponsorBlock(context)) {
        addOption("--sponsorblock-remove", "sponsor,selfpromo,interaction")
    }
    if (job.audio) {
        val format = Options.audioFormat(context)
        addOption("-x")
        addOption("--audio-format", format)
        addOption("--audio-quality", "0")
        // Ogg covers need a library the bundled Python lacks
        if (format != "opus") addOption("--embed-thumbnail")
    } else {
        addOption("-f", "bv*+ba/b")
        addOption("-S", sortFor(job.quality))
        addOption("--merge-output-format", "mp4")
        addOption("--embed-thumbnail")
        if (Options.subtitles(context)) {
            addOption("--write-subs")
            addOption("--write-auto-subs")
            addOption("--sub-langs", "en.*,${java.util.Locale.getDefault().language}.*")
            addOption("--embed-subs")
        }
        // Instagram photos have no video formats; their full image is the "thumbnail".
        // Instagram only: elsewhere this would turn a blocked video into a saved cover.
        // photo posts on profiles: the picture is the post's "thumbnail"
        if ("instagram.com" in job.url || job.profile != null && job.profile.kind != ProfileOptions.VIDEOS) {
            addOption("--ignore-no-formats-error")
            addOption("--write-thumbnail")
            addOption("--convert-thumbnails", "jpg")
        }
    }
    job.profile?.let { profile ->
        if (profile.limit > 0) addOption("--playlist-items", "1:${profile.limit}")
        // gentle with the site, which otherwise tends to block long runs
        if (Options.getBoolean(context, "profileSleep", true)) {
            addOption("--sleep-requests", "1")
            addOption("--sleep-interval", "1")
            addOption("--max-sleep-interval", "3")
        }
        if (profile.kind == ProfileOptions.IMAGES) {
            addOption("--skip-download")
            addOption("--force-write-archive")
        }
    }
}

