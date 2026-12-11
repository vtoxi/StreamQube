package com.vtoxi.streamqube

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.io.File
import java.util.concurrent.Executors

/** Folder words that tell which app saved a video. Checked in order, on the lower-case path. */
private val APP_FOLDERS = listOf(
    "whatsapp business" to "WhatsApp Business", "whatsapp" to "WhatsApp", "telegram" to "Telegram",
    "snaptube" to "Snaptube", "vidmate" to "VidMate", "tubemate" to "TubeMate", "instagram" to "Instagram",
    "tiktok" to "TikTok", "musically" to "TikTok", "messenger" to "Messenger", "facebook" to "Facebook",
    "snapchat" to "Snapchat", "twitter" to "X", "ucdownloads" to "UC Browser", "xender" to "Xender",
    "shareit" to "SHAREit", "bluetooth" to "Bluetooth", "screenrecord" to "Screen recordings",
    "screen recordings" to "Screen recordings", "dcim/camera" to "Camera", "streamqube" to "StreamQube",
    "prism" to "StreamQube", "imo" to "imo", "viber" to "Viber", "signal" to "Signal", "movies" to "Movies",
    "download" to "Downloads",
)

/** Extensions downloader apps use to hide videos from the gallery; such files are checked by content. */
private val DISGUISED = setOf("", "tmp", "dat", "bin", "video", "exo", "v", "download", "cache", "temp")

data class FoundVideo(val file: File, val app: String, val hidden: Boolean)

/** Which app a path belongs to, from its folder names. */
fun appForPath(path: String): String {
    val lower = path.lowercase()
    return APP_FOLDERS.firstOrNull { (word, _) -> "/$word" in lower }?.second
        ?: path.substringBeforeLast('/').substringAfterLast('/').ifEmpty { "Phone storage" }
}

/**
 * Finds videos other apps downloaded, including ones kept in hidden folders or under disguised names
 * that the gallery never shows, and plays them in StreamQube. Apps that encrypt their downloads in
 * their own private storage (YouTube's offline videos, for example) cannot be read by any other app.
 */
class FindVideosActivity : AppCompatActivity() {
    private var groups: Map<String, List<FoundVideo>> = emptyMap()
    private var openGroup: String? = null
    private var hiddenOnly = false
    private val scanner = Executors.newSingleThreadExecutor()
    private val thumbs = Executors.newFixedThreadPool(3)
    private val adapter = Adapter()
    private var rows: List<Any> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (12 * resources.displayMetrics.density).toInt()
        val toolbar = MaterialToolbar(this).apply {
            title = "Videos from other apps"
            setNavigationIcon(R.drawable.ic_back)
            navigationContentDescription = "Back"
            setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
            menu.add("Scan again").setOnMenuItemClickListener { scan(); true }
        }
        val status = TextView(this).apply { id = View.generateViewId(); setPadding(pad * 2, 0, pad * 2, pad / 2) }
        val bar = LinearProgressIndicator(this).apply { isIndeterminate = true; visibility = View.GONE }
        val filters = ChipGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
            setPadding(pad, 0, pad, 0)
            val all = Chip(this@FindVideosActivity, null, com.google.android.material.R.attr.chipStyle).apply {
                text = "All"; isCheckable = true; isChecked = true; id = View.generateViewId()
            }
            val hidden = Chip(this@FindVideosActivity, null, com.google.android.material.R.attr.chipStyle).apply {
                text = "Hidden from gallery"; isCheckable = true; id = View.generateViewId()
            }
            addView(all)
            addView(hidden)
            setOnCheckedStateChangeListener { _, ids ->
                hiddenOnly = ids.firstOrNull() == hidden.id
                show()
            }
        }
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@FindVideosActivity)
            adapter = this@FindVideosActivity.adapter
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(toolbar)
            addView(status)
            addView(bar)
            addView(filters)
            addView(list)
        })
        statusView = status
        progress = bar
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (openGroup != null) {
                    openGroup = null
                    show()
                } else finish()
            }
        })
        val cached = lastScan
        if (cached != null) {
            groups = cached
            show()
        }
    }

    private lateinit var statusView: TextView
    private lateinit var progress: LinearProgressIndicator

    override fun onResume() {
        super.onResume()
        if (!Storage.hasAccess(this)) {
            statusView.text = "Allow access to all files so StreamQube can look in other apps' folders."
            Storage.requestAccess(this)
        } else if (lastScan == null) scan()
    }

    override fun onDestroy() {
        super.onDestroy()
        scanner.shutdownNow()
        thumbs.shutdownNow()
    }

    private fun scan() {
        if (scanning || !Storage.hasAccess(this)) return
        scanning = true
        progress.visibility = View.VISIBLE
        statusView.text = "Looking through your storage…"
        scanner.execute {
            val found = mutableListOf<FoundVideo>()
            val root = Storage.root
            val skip = setOf(
                File(root, "Android/data").absolutePath, File(root, "Android/obb").absolutePath, Vault.folder.absolutePath
            )
            var checked = 0
            root.walkTopDown()
                .maxDepth(12)
                .onEnter { it.absolutePath !in skip }
                .filter { it.isFile }
                .forEach { file ->
                    if (++checked % 500 == 0) runOnUiThread { statusView.text = "Looked at $checked files…" }
                    val ext = file.extension.lowercase()
                    val video = ext in VIDEO_EXTENSIONS ||
                        (ext in DISGUISED && file.length() > 2_000_000 && sniffVideo(file))
                    if (!video || file.length() < 100_000) return@forEach
                    val path = file.absolutePath
                    val hidden = "/." in path.removePrefix(root.absolutePath) || ext !in VIDEO_EXTENSIONS ||
                        generateSequence(file.parentFile) { it.parentFile }.takeWhile { it != root }.any { File(it, ".nomedia").exists() }
                    found += FoundVideo(file, appForPath(path.removePrefix(root.absolutePath)), hidden)
                }
            val result = found.sortedByDescending { it.file.lastModified() }.groupBy { it.app }
            runOnUiThread {
                scanning = false
                lastScan = result
                groups = result
                progress.visibility = View.GONE
                show()
            }
        }
    }

    private fun show() {
        val visible = groups.mapValues { (_, videos) -> videos.filter { !hiddenOnly || it.hidden } }.filterValues { it.isNotEmpty() }
        val group = openGroup
        rows = if (group == null) visible.entries.sortedByDescending { it.value.size }.map { it.key to it.value }
        else visible[group].orEmpty()
        val total = visible.values.sumOf { it.size }
        statusView.text = when {
            scanning -> statusView.text
            group != null -> "$group · ${rows.size} videos"
            total == 0 -> "No videos found. Apps that encrypt downloads (such as YouTube offline) cannot be read by other apps."
            else -> "$total videos in ${visible.size} places. Tap one to play it here."
        }
        adapter.notifyDataSetChanged()
    }

    private fun play(videos: List<FoundVideo>, index: Int) =
        PlayQueue.play(this, videos.map { Uri.fromFile(it.file) to it.file.name }, index)

    private fun menu(anchor: View, video: FoundVideo) {
        PopupMenu(this, anchor).apply {
            val play = menu.add("Play")
            val folder = menu.add("Open its folder")
            val save = menu.add("Copy to Download/StreamQube")
            val vault = menu.add("Move to vault")
            val edit = menu.add("Edit (trim, compress, GIF…)")
            setOnMenuItemClickListener {
                when (it) {
                    play -> play(listOf(video), 0)
                    edit -> EditActivity.open(this@FindVideosActivity, video.file)
                    folder -> startActivity(Intent(this@FindVideosActivity, FilesActivity::class.java).putExtra("path", video.file.parent))
                    save -> work("Copied") {
                        val name = if (video.file.extension.lowercase() in VIDEO_EXTENSIONS) video.file.name else video.file.name + ".mp4"
                        video.file.inputStream().use { input -> saveToDownloads(this@FindVideosActivity, name, input, "Found") }
                    }
                    vault -> work("Moved to the vault") {
                        Vault.hide(this@FindVideosActivity, listOf(video.file))
                        lastScan = lastScan?.mapValues { (_, v) -> v.filter { f -> f.file != video.file } }
                        groups = lastScan.orEmpty()
                    }
                }
                true
            }
            show()
        }
    }

    private fun work(done: String, action: () -> Unit) {
        scanner.execute {
            val result = runCatching(action)
            runOnUiThread {
                Toast.makeText(this, result.fold({ done }, { "Failed: ${it.message}" }), Toast.LENGTH_SHORT).show()
                show()
            }
        }
    }

    private class Holder(view: View) : RecyclerView.ViewHolder(view)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(layoutInflater.inflate(R.layout.row, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val view = holder.itemView
            val title = view.findViewById<TextView>(R.id.title)
            val subtitle = view.findViewById<TextView>(R.id.subtitle)
            val more = view.findViewById<View>(R.id.more)
            val row = rows[position]
            if (row is Pair<*, *>) {
                val name = row.first as String
                @Suppress("UNCHECKED_CAST") val videos = row.second as List<FoundVideo>
                title.text = name
                val hidden = videos.count { it.hidden }
                subtitle.text = listOfNotNull(
                    "${videos.size} video${if (videos.size == 1) "" else "s"}",
                    Formatter.formatShortFileSize(this@FindVideosActivity, videos.sumOf { it.file.length() }),
                    if (hidden > 0) "$hidden hidden" else null
                ).joinToString(" · ")
                bindThumbnail(view.findViewById(R.id.icon), videos.first().file, Kind.VIDEO, thumbs)
                more.visibility = View.GONE
                view.setOnClickListener {
                    openGroup = name
                    show()
                }
                view.setOnLongClickListener(null)
            } else {
                val video = row as FoundVideo
                val all = rows.filterIsInstance<FoundVideo>()
                title.text = video.file.name
                subtitle.text = listOfNotNull(
                    Formatter.formatShortFileSize(this@FindVideosActivity, video.file.length()),
                    DateUtils.getRelativeTimeSpanString(video.file.lastModified()).toString(),
                    if (video.hidden) "hidden" else null
                ).joinToString(" · ")
                bindThumbnail(view.findViewById(R.id.icon), video.file, Kind.VIDEO, thumbs)
                more.visibility = View.VISIBLE
                more.setOnClickListener { menu(it, video) }
                view.setOnClickListener { play(all, all.indexOf(video)) }
                view.setOnLongClickListener { menu(more, video); true }
            }
        }
    }

    companion object {
        /** Kept while the app runs, so coming back does not rescan. */
        private var lastScan: Map<String, List<FoundVideo>>? = null
        private var scanning = false
    }
}
