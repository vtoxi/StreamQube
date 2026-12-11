package com.vtoxi.streamqube

import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A channel or profile whose new uploads are saved by themselves. */
object Follow {
    private const val KEY = "follow"
    private const val WORK = "follow-check"

    fun list(context: Context) = Saved.list(context, KEY)

    private fun seenPrefs(context: Context) = context.getSharedPreferences("followSeen", Context.MODE_PRIVATE)

    private fun seen(context: Context, channel: String): Set<String> =
        seenPrefs(context).getStringSet(channel, emptySet()).orEmpty()

    private fun markSeen(context: Context, channel: String, urls: Collection<String>) =
        seenPrefs(context).edit().putStringSet(channel, (seen(context, channel) + urls).toList().takeLast(300).toSet()).apply()

    /** YouTube channel pages list their uploads under /videos. */
    fun listAddress(url: String): String {
        val clean = url.substringBefore('?').trimEnd('/')
        val youtubeChannel = isYouTube(clean) && Regex("""youtube\.com/(@[^/]+|channel/[^/]+|c/[^/]+|user/[^/]+)$""").containsMatchIn(clean)
        return if (youtubeChannel) "$clean/videos" else url
    }

    /**
     * Starts following. What is there now counts as already seen, so only later uploads are saved.
     * Call off the main thread.
     */
    fun add(context: Context, url: String, name: String) {
        Saved.add(context, KEY, Station(name, url, "Following"))
        markSeen(context, url, runCatching { latest(context, url) }.getOrDefault(emptyList()).map { it.second })
        schedule(context)
    }

    fun remove(context: Context, url: String) {
        Saved.remove(context, KEY, url)
        seenPrefs(context).edit().remove(url).apply()
        schedule(context)
    }

    /** The newest uploads as (title, address), newest first. Call off the main thread. */
    fun latest(context: Context, url: String): List<Pair<String, String>> {
        DownloadService.initEngine(context.applicationContext)
        val request = YoutubeDLRequest(listAddress(url)).apply {
            addOption("--flat-playlist")
            addOption("--playlist-end", "6")
            addOption("--js-runtimes", "quickjs:${context.applicationInfo.nativeLibraryDir}/libqjs.so")
            addOption("--print", "%(title)s\t%(webpage_url,url)s")
            val cookies = File(context.filesDir, "cookies.txt")
            if (cookies.exists()) addOption("--cookies", cookies.absolutePath)
        }
        val out = YoutubeDL.getInstance().execute(request).out
        return out.lineSequence().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size == 2 && parts[1].startsWith("http")) parts[0] to parts[1] else null
        }.toList()
    }

    /** Checks every 6 hours while anything is followed, on Wi-Fi when downloads are Wi-Fi only. */
    fun schedule(context: Context) {
        val work = WorkManager.getInstance(context)
        if (list(context).isEmpty()) {
            work.cancelUniqueWork(WORK)
            return
        }
        val network = if (Options.wifiOnly(context)) NetworkType.UNMETERED else NetworkType.CONNECTED
        val request = PeriodicWorkRequestBuilder<FollowWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network).setRequiresStorageNotLow(true).build())
            .build()
        work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun checkNow(context: Context) {
        WorkManager.getInstance(context).enqueue(
            OneTimeWorkRequestBuilder<FollowWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
        )
    }

    /** Saves whatever is new on each followed channel. Runs in the background worker. */
    fun download(context: Context, progress: (String) -> Unit): Int {
        var saved = 0
        val manager = context.getSystemService(NotificationManager::class.java)
        for (channel in list(context)) {
            val fresh = runCatching { latest(context, channel.url) }.getOrDefault(emptyList())
                .filter { it.second !in seen(context, channel.url) }
                .reversed() // oldest first, so they arrive in order
            for ((title, url) in fresh) {
                progress("${channel.name}: $title")
                val id = (System.currentTimeMillis() % 1_000_000).toInt() + 2_000_000
                val dir = File(context.cacheDir, "follow$id").apply { deleteRecursively(); mkdirs() }
                val ok = runCatching {
                    runDownload(context, Job(id, url, false, savedQuality(context)), dir, { _, _ -> }) { false }
                }.isSuccess
                dir.deleteRecursively()
                // a video that fails is still marked, so one broken upload does not retry forever
                markSeen(context, channel.url, listOf(url))
                if (ok) {
                    saved++
                    manager.notify(id, notification(context, "New from ${channel.name}", title))
                }
            }
        }
        return saved
    }
}

class FollowWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        runCatching { setForegroundAsync(info("Checking followed channels…")).get() }
        Follow.download(applicationContext) { text -> runCatching { setForegroundAsync(info(text)) } }
        return Result.success()
    }

    private fun info(text: String): ForegroundInfo {
        val note = notification(applicationContext, "Following", text, -1)
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(4, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(4, note)
    }
}

/** Followed channels: add, remove, check now. */
class FollowingActivity : AppCompatActivity() {
    private var channels: List<Station> = emptyList()
    private val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = channels.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(layoutInflater.inflate(R.layout.row, parent, false)) {}

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val channel = channels[position]
            bindStation(holder.itemView, channel.copy(details = channel.url), R.drawable.ic_person, null, null)
            holder.itemView.setOnClickListener { BrowserActivity.open(this@FollowingActivity, channel.url) }
            holder.itemView.findViewById<View>(R.id.more).apply {
                visibility = View.VISIBLE
                setOnClickListener { confirmRemove(channel) }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (12 * resources.displayMetrics.density).toInt()
        val toolbar = MaterialToolbar(this).apply {
            title = "Following"
            setNavigationIcon(R.drawable.ic_back)
            navigationContentDescription = "Back"
            setNavigationOnClickListener { finish() }
            menu.add("Check now").setOnMenuItemClickListener {
                Follow.checkNow(this@FollowingActivity)
                Toast.makeText(this@FollowingActivity, "Checking. New videos appear in Downloads.", Toast.LENGTH_SHORT).show()
                true
            }
        }
        val note = TextView(this).apply {
            setPadding(pad * 2, 0, pad * 2, pad)
            text = "New uploads from these channels download by themselves every few hours, at the quality chosen in Downloads."
        }
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@FollowingActivity)
            adapter = this@FollowingActivity.adapter
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        val add = MaterialButton(this).apply {
            text = "Follow a channel"
            setIconResource(R.drawable.ic_person)
            setOnClickListener { askAddress() }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(toolbar)
            addView(note)
            addView(list)
            addView(add, LinearLayout.LayoutParams(-1, -2).apply { setMargins(pad, pad, pad, pad) })
        })
    }

    override fun onResume() {
        super.onResume()
        channels = Follow.list(this)
        adapter.notifyDataSetChanged()
    }

    private fun askAddress() {
        val input = EditText(this).apply { hint = "https://www.youtube.com/@channel"; isSingleLine = true }
        val margin = (24 * resources.displayMetrics.density).toInt()
        MaterialAlertDialogBuilder(this)
            .setTitle("Channel or profile address")
            .setView(FrameLayout(this).apply { setPadding(margin, 0, margin, 0); addView(input) })
            .setPositiveButton("Follow") { _, _ ->
                val url = firstUrl(input.text) ?: return@setPositiveButton
                follow(this, url, url.substringAfter("://").substringAfter('/').trimEnd('/').ifEmpty { url }) { onResume() }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmRemove(channel: Station) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Stop following ${channel.name}?")
            .setPositiveButton("Stop") { _, _ ->
                Follow.remove(this, channel.url)
                onResume()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    companion object {
        /** Adds in the background (it reads the channel once) and reports back. */
        fun follow(activity: AppCompatActivity, url: String, name: String, done: () -> Unit = {}) {
            Toast.makeText(activity, "Following $name…", Toast.LENGTH_SHORT).show()
            val app = activity.applicationContext
            thread {
                Follow.add(app, url, name)
                activity.runOnUiThread {
                    Toast.makeText(app, "Following $name. New uploads will download by themselves.", Toast.LENGTH_LONG).show()
                    done()
                }
            }
        }
    }
}
