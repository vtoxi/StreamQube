package com.vtoxi.streamqube

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.LruCache
import android.util.Size
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.textfield.TextInputLayout
import java.util.concurrent.Executors
import kotlin.concurrent.thread


/** The link box, progress, failures and saved files. */
class DownloadsFragment : SelectScreen(R.layout.fragment_downloads) {
    private val loader = Executors.newSingleThreadExecutor()
    private val thumbnails = LruCache<Uri, Bitmap>(150)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val link = findViewById<EditText>(R.id.link)
        val linkLayout = findViewById<TextInputLayout>(R.id.linkLayout)
        fun showEndIcon() {
            val empty = link.text.isEmpty()
            linkLayout.setEndIconDrawable(if (empty) R.drawable.ic_paste else R.drawable.ic_close)
            linkLayout.endIconContentDescription = if (empty) "Paste link" else "Clear link"
        }
        link.doAfterTextChanged { showEndIcon() }
        linkLayout.setEndIconOnClickListener {
            if (link.text.isNotEmpty()) return@setEndIconOnClickListener link.text.clear()
            val clip = getSystemService(ClipboardManager::class.java).primaryClip
            val url = firstUrl(clip?.getItemAt(0)?.coerceToText(ctx))
            if (url == null) toast("No link on the clipboard") else link.setText(url)
        }
        fun download(audio: Boolean) {
            val url = firstUrl(link.text) ?: return toast("Paste a link first")
            DownloadService.start(ctx, url, audio, savedQuality(ctx))
            link.text.clear()
        }
        findViewById<View>(R.id.video).setOnClickListener { download(false) }
        findViewById<View>(R.id.audio).setOnClickListener { download(true) }

        bindQuality(findViewById(R.id.quality))
        findViewById<View>(R.id.cancel).setOnClickListener { DownloadService.cancelAll() }
        findViewById<EditText>(R.id.downloadSearch).doAfterTextChanged { showRecent() }
        findViewById<View>(R.id.clear).setOnClickListener { clearAll() }
        findViewById<ChipGroup>(R.id.filters).setOnCheckedStateChangeListener { _, _ ->
            clearSelection()
            showRecent()
        }
        setUpSelection()
    }

    /** The cards on screen, and the files each stands for, by key: a file's address or a group's folder. */
    private val cards = LinkedHashMap<String, View>()
    private val cardFiles = HashMap<String, List<Saved>>()

    override fun allKeys() = cards.keys.toList()
    override fun filesOf(key: String) = cardFiles[key].orEmpty().map { Picked(it.uri, it.name, it.mime) }
    override fun isGroup(key: String) = cardFiles[key].orEmpty().size > 1
    override fun filesChanged() = showRecent()

    /** In place, so the page stays where it is scrolled to. */
    override fun drawSelection() = cards.forEach { (key, card) ->
        val picked = key in selected
        val inset = (12 * resources.displayMetrics.density).toInt()
        card.setBackgroundResource(if (picked) R.drawable.row_card_picked else R.drawable.row_card)
        card.setPadding(inset, inset, inset, inset)
        card.findViewById<View>(R.id.icon).foreground =
            if (picked) ContextCompat.getDrawable(ctx, R.drawable.selected_overlay) else null
        card.findViewById<View>(R.id.more).visibility = if (selecting) View.GONE else View.VISIBLE
        androidx.core.view.ViewCompat.setStateDescription(card, if (picked) "Selected" else null)
    }

    override fun onResume() {
        super.onResume()
        DownloadService.listener = ::showProgress
        shownJobs = 0
        showProgress()
        showFailed()
        showRecent()
        // the clipboard is only readable once the window has focus
        view?.post { fillFromClipboard() }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        jobViews.clear()
        cards.clear()
        cardFiles.clear()
    }

    override fun onPause() {
        super.onPause()
        DownloadService.listener = null
    }

    override fun onDestroy() {
        super.onDestroy()
        loader.shutdown()
    }

    /** The clipboard is only readable while focused, so a newly copied link is filled in here. */
    fun fillFromClipboard() {
        if (view == null) return
        val link = findViewById<EditText>(R.id.link)
        if (link.text.isNotEmpty()) return
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        val url = firstUrl(clip?.getItemAt(0)?.coerceToText(ctx)) ?: return
        val prefs = getSharedPreferences("prism", android.content.Context.MODE_PRIVATE)
        if (prefs.getString("filled", null) == url) return
        prefs.edit().putString("filled", url).apply()
        link.setText(url)
    }

    private val jobViews = HashMap<Int, View>()
    private var shownJobs = 0

    /** One line per queued link, with its own progress and cancel button. */
    private fun showProgress() {
        val jobs = DownloadService.jobs
        findViewById<View>(R.id.progressCard).visibility = if (jobs.isEmpty()) View.GONE else View.VISIBLE
        val running = jobs.count { it.running }
        findViewById<TextView>(R.id.queueTitle).text =
            if (jobs.size == running) "Downloading $running" else "Downloading $running · ${jobs.size - running} waiting"
        val list = findViewById<LinearLayout>(R.id.jobs)
        val ids = jobs.map { it.id }.toSet()
        jobViews.keys.filter { it !in ids }.forEach { list.removeView(jobViews.remove(it)) }
        for (job in jobs.sortedByDescending { it.running }) {
            val item = jobViews.getOrPut(job.id) {
                layoutInflater.inflate(R.layout.job, list, false).also { view ->
                    list.addView(view)
                    view.findViewById<TextView>(R.id.jobTitle).text = job.profile?.let { "${platformOf(job.url)} · ${it.name.ifBlank { profileSlug(job.url) }}" }
                        ?: ((if (job.audio) "Audio · " else "${qualityLabel(job.quality)} · ") + job.url.substringAfter("://"))
                    view.findViewById<View>(R.id.jobCancel).setOnClickListener { DownloadService.cancel(job.id) }
                }
            }
            item.findViewById<TextView>(R.id.jobText).text = job.text
            item.findViewById<CircularProgressIndicator>(R.id.jobRing).apply {
                val unknown = job.percent < 0
                if (isIndeterminate != unknown) {
                    // the indicator only allows switching modes while hidden
                    visibility = View.GONE
                    isIndeterminate = unknown
                    visibility = View.VISIBLE
                }
                if (!unknown) setProgressCompat(job.percent, true)
            }
            item.findViewById<TextView>(R.id.jobPercent).apply {
                text = "${job.percent}%"
                visibility = if (job.percent < 0) View.GONE else View.VISIBLE
            }
        }
        // a finished job adds a file or a failure, so those lists are refreshed when the queue shrinks
        if (jobs.size < shownJobs || jobs.isEmpty()) {
            showFailed()
            showRecent()
        }
        shownJobs = jobs.size
    }

    private fun showFailed() {
        val list = findViewById<LinearLayout>(R.id.failed)
        list.removeAllViews()
        Failures.list(ctx).forEach { failure ->
            fun retry() {
                Failures.remove(ctx, failure.url)
                DownloadService.start(ctx, failure.url, failure.audio, failure.quality)
                showFailed()
            }
            val reason = failure.error.substringBefore('\n').removePrefix("ERROR: ")
            val item = row(list, R.drawable.ic_refresh, failure.url.substringAfter("://"), reason) { retry() }
            val more = item.findViewById<View>(R.id.more)
            more.visibility = View.VISIBLE
            more.setOnClickListener {
                PopupMenu(ctx, more).apply {
                    listOf("Retry", "Remove").forEach { menu.add(it) }
                    setOnMenuItemClickListener {
                        if (it.title == "Retry") retry()
                        else {
                            Failures.remove(ctx, failure.url)
                            showFailed()
                        }
                        true
                    }
                    show()
                }
            }
        }
        val visibility = if (list.childCount == 0) View.GONE else View.VISIBLE
        findViewById<View>(R.id.failedTitle).visibility = visibility
        findViewById<View>(R.id.failedCard).visibility = visibility
    }

    /** A picture for videos and photos; audio, and anything without one, keeps its type icon. */
    private fun showThumbnail(view: ImageView, uri: Uri, mime: String) {
        val size = (56 * resources.displayMetrics.density).toInt()
        view.layoutParams = view.layoutParams.apply { width = size; height = size }
        view.setBackgroundResource(R.drawable.thumb_large)
        view.clipToOutline = true
        view.scaleType = ImageView.ScaleType.CENTER
        fun set(bitmap: Bitmap) {
            view.scaleType = ImageView.ScaleType.CENTER_CROP
            view.setImageBitmap(bitmap)
        }
        if (!mime.startsWith("video") && !mime.startsWith("image")) return
        thumbnails.get(uri)?.let { return set(it) }
        loader.execute {
            // files without artwork keep their type icon
            val bitmap = runCatching { contentResolver.loadThumbnail(uri, Size(160, 160), null) }.getOrNull() ?: return@execute
            runOnUiThread {
                thumbnails.put(uri, bitmap)
                set(bitmap)
            }
        }
    }

    /** The folders a single link saves into; any other first folder is a profile's site. */
    private val CATEGORIES = setOf("Videos", "Audio", "Reels", "Stories", "Posts", "Statuses", "Photos", "Edited", "Restored", "Recordings")

    private data class Saved(val uri: Uri, val name: String, val size: Long, val added: Long, val mime: String, val path: String)

    /** The app can query its own MediaStore entries without any storage permission. */
    private fun savedFiles(): List<Saved> {
        // the whole media index, not only Downloads: there Android lists just the entries this install made, so
        // files an earlier install or test build saved would be missing (they show with media access)
        val collection = MediaStore.Files.getContentUri("external")
        val columns = arrayOf(
            MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.SIZE,
            MediaStore.Downloads.DATE_ADDED, MediaStore.Downloads.MIME_TYPE, MediaStore.Downloads.RELATIVE_PATH
        )
        val found = mutableListOf<Saved>()
        contentResolver.query(
            collection, columns, "${MediaStore.Downloads.RELATIVE_PATH} LIKE ? OR ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
            arrayOf("Download/StreamQube%", "Download/Prism%"),
            "${MediaStore.Downloads.DATE_ADDED} DESC"
        )?.use {
            while (it.moveToNext()) {
                found += Saved(
                    ContentUris.withAppendedId(collection, it.getLong(0)), it.getString(1), it.getLong(2),
                    it.getLong(3), it.getString(4) ?: "*/*", it.getString(5)
                )
            }
        }
        return found
    }

    private fun showRecent() {
        val list = findViewById<LinearLayout>(R.id.recent)
        list.removeAllViews()
        cards.clear()
        cardFiles.clear()
        val wanted = when (findViewById<ChipGroup>(R.id.filters).checkedChipId) {
            R.id.filterStories -> "Stories"
            R.id.filterReels -> "Reels"
            R.id.filterPosts -> "Posts"
            R.id.filterStatuses -> "Statuses"
            R.id.filterPhotos -> "Photos"
            R.id.filterVideo -> "Videos"
            R.id.filterAudio -> "Audio"
            else -> null
        }
        // files of one multi-item download share a folder: Download/StreamQube/<category>/<group>/
        val clearedAt = getSharedPreferences("prism", android.content.Context.MODE_PRIVATE).getLong("clearedAt", 0)
        // a profile's files sit in Download/StreamQube/<Platform>/<profile>/..., and show as one card
        val groups = savedFiles().filter { it.added > clearedAt }.groupBy {
            val parts = it.path.trimEnd('/').split('/')
            when {
                parts.size >= 4 && parts[2] !in CATEGORIES -> parts.take(4).joinToString("/")
                parts.size > 3 -> it.path
                else -> it.uri.toString()
            }
        }
        for ((key, files) in groups) {
            if (list.childCount >= 150) break
            val first = files.minBy { it.name }
            val parts = first.path.trimEnd('/').split('/')
            // files saved before there were category folders are classed by their type
            val category = parts.getOrNull(2) ?: when {
                first.mime.startsWith("audio") -> "Audio"
                first.mime.startsWith("image") -> "Posts"
                else -> "Videos"
            }
            if (wanted != null && category != wanted) continue
            val label = when (category) {
                "Stories" -> "Story"
                "Reels" -> "Reel"
                "Posts" -> "Post"
                "Statuses" -> "Status"
                "Videos" -> "Video"
                "Photos" -> "Photo"
                else -> category
            }
            val icon = when {
                first.mime.startsWith("audio") -> R.drawable.ic_music
                first.mime.startsWith("video") -> R.drawable.ic_play
                first.mime.startsWith("image") -> R.drawable.ic_image
                else -> R.drawable.ic_download
            }
            val isProfile = parts.size >= 4 && category !in CATEGORIES
            val title = if (isProfile) "${parts[2]} · ${parts[3]}" else if (files.size == 1) first.name else parts.last()
            if (!title.contains(findViewById<EditText>(R.id.downloadSearch).text.toString().trim(), ignoreCase = true)) continue
            val details = listOfNotNull(
                label,
                if (files.size > 1) "${files.size} items" else null,
                Formatter.formatShortFileSize(ctx, files.sumOf { it.size }),
                DateUtils.getRelativeTimeSpanString(first.added * 1000)
            ).joinToString(" · ")
            val item = row(list, icon, title, details) {
                when {
                    selecting -> toggle(key)
                    // a profile opens as a folder of pictures, where the file manager can reach it
                    isProfile && Storage.hasAccess(ctx) -> startActivity(
                        Intent(ctx, FilesActivity::class.java).putExtra("path", java.io.File(Storage.root, key).absolutePath)
                    )
                    files.size == 1 -> open(first)
                    else -> showItems(title, files)
                }
            }
            cards[key] = item
            cardFiles[key] = files
            val unit = resources.displayMetrics.density
            (item.layoutParams as LinearLayout.LayoutParams).bottomMargin = (8 * unit).toInt()
            showThumbnail(item.findViewById(R.id.icon), first.uri, first.mime)
            val more = item.findViewById<View>(R.id.more)
            val menu = {
                if (files.size == 1) fileMenu(more, first.uri, first.name, first.mime, first.path) else groupMenu(more, title, files)
            }
            more.setOnClickListener { menu() }
            item.setOnLongClickListener {
                toggle(key)
                true
            }
        }
        keepSelected(cards.keys)
        drawSelection()
        val empty = list.childCount == 0
        findViewById<View>(R.id.empty).visibility = if (empty) View.VISIBLE else View.GONE
        val filtered = wanted != null || findViewById<EditText>(R.id.downloadSearch).text.isNotBlank()
        findViewById<TextView>(R.id.emptyText).text = if (filtered) "Nothing matches this filter or search."
            else "Nothing saved yet. Paste a link above, or browse a site from Home."
    }

    private fun clearAll() {
        val prefs = getSharedPreferences("prism", android.content.Context.MODE_PRIVATE)
        val files = savedFiles()
        val hidden = files.count { it.added <= prefs.getLong("clearedAt", 0) }
        fun clearList() {
            prefs.edit().putLong("clearedAt", System.currentTimeMillis() / 1000).apply()
            Failures.clear(ctx)
            showFailed()
            showRecent()
        }
        val actions = mutableListOf<Pair<String, () -> Unit>>(
            "Clear the list, keep the files" to {
                clearList()
                toast("List cleared. Your files are still in Download/StreamQube")
            },
            "Clear and delete the files" to { confirmDeleteAll(files) { clearList() } },
        )
        if (hidden > 0) actions.add("Show cleared items again" to {
            prefs.edit().remove("clearedAt").apply()
            showRecent()
        })
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Clear all downloads")
            .setItems(actions.map { it.first }.toTypedArray()) { _, i -> actions[i].second() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Includes files hidden by an earlier "keep the files" clear, so the count is stated. */
    private fun confirmDeleteAll(files: List<Saved>, after: () -> Unit) {
        if (files.isEmpty()) return after()
        val size = Formatter.formatShortFileSize(ctx, files.sumOf { it.size })
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Delete ${files.size} files?")
            .setMessage("Every file StreamQube saved ($size) will be permanently deleted from this phone. This cannot be undone.")
            .setPositiveButton("Delete") { _, _ ->
                val deleted = files.count { runCatching { contentResolver.delete(it.uri, null, null) }.getOrDefault(0) > 0 }
                if (deleted < files.size) toast("${files.size - deleted} files could not be deleted")
                // keep anything that could not be deleted visible
                if (deleted == files.size) after() else showRecent()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun playable(mime: String) = mime.startsWith("video") || mime.startsWith("audio")

    /** Video and audio play here, queued with the rest of the downloads; other files open elsewhere. */
    private fun open(file: Saved) {
        if (!playable(file.mime)) return send(Intent(Intent.ACTION_VIEW).setDataAndType(file.uri, file.mime))
        val queue = savedFiles().filter { playable(it.mime) }
        PlayQueue.play(ctx, queue.map { it.uri to it.name }, queue.indexOfFirst { it.uri == file.uri }.coerceAtLeast(0))
    }

    private fun showItems(title: String, files: List<Saved>) {
        val sorted = files.sortedBy { it.name }
        val labels = sorted.mapIndexed { i, file ->
            "${if (file.mime.startsWith("video")) "Video" else "Photo"} ${i + 1}"
        }.toTypedArray()
        MaterialAlertDialogBuilder(ctx)
            .setTitle(title)
            .setItems(labels) { _, i -> open(sorted[i]) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun groupMenu(anchor: View, title: String, files: List<Saved>) {
        PopupMenu(ctx, anchor).apply {
            listOf("Share all", "Delete all").forEach { menu.add(it) }
            setOnMenuItemClickListener { item ->
                if (item.title == "Share all") {
                    val uris = ArrayList(files.map { it.uri })
                    val share = Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*")
                        .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    // the read grant travels with the clip data
                    share.clipData = ClipData.newRawUri(null, uris.first()).apply {
                        uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                    }
                    send(Intent.createChooser(share, null))
                } else {
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle("Delete ${files.size} files?")
                        .setMessage("$title will be permanently deleted from this phone.")
                        .setPositiveButton("Delete") { _, _ ->
                            change("Could not delete") { files.sumOf { contentResolver.delete(it.uri, null, null) } }
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
                true
            }
            show()
        }
    }

    private fun fileMenu(anchor: View, uri: Uri, name: String, mime: String, path: String) {
        PopupMenu(ctx, anchor).apply {
            listOf("Share", "Open with", "Edit", "Rename", "Move to vault", "Delete").forEach { menu.add(it) }
            setOnMenuItemClickListener {
                when (it.title) {
                    "Share" -> send(Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri), null
                    ))
                    "Open with" -> send(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime), null))
                    "Rename" -> rename(uri, name)
                    "Move to vault" -> moveToVault(Storage.fileFor(path, name))
                    "Edit" -> if (Storage.hasAccess(ctx)) EditActivity.open(ctx, Storage.fileFor(path, name)) else {
                        toast("Allow access to all files first")
                        Storage.requestAccess(requireActivity())
                    }
                    "Delete" -> delete(uri, name)
                }
                true
            }
            show()
        }
    }

    /** Hides a download behind the vault PIN; needs all-files access to move it. */
    private fun moveToVault(file: java.io.File) {
        if (!Storage.hasAccess(ctx)) {
            toast("Allow access to all files first")
            return Storage.requestAccess(requireActivity())
        }
        thread {
            val moved = runCatching { Vault.hide(applicationContext, listOf(file)) }.getOrDefault(0)
            runOnUiThread {
                toast(if (moved == 1) "Moved to the vault" else "Could not move it")
                showRecent()
            }
        }
    }

    private fun rename(uri: Uri, name: String) {
        val input = EditText(ctx).apply { setText(name.substringBeforeLast('.')); maxLines = 3 }
        val margin = (24 * resources.displayMetrics.density).toInt()
        val frame = FrameLayout(ctx).apply { setPadding(margin, 0, margin, 0); addView(input) }
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Rename")
            .setView(frame)
            .setPositiveButton("Rename") { _, _ ->
                val new = renamed(name, input.text.toString()) ?: return@setPositiveButton toast("Enter a name")
                change("Could not rename") {
                    contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, new) }, null, null)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun delete(uri: Uri, name: String) {
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Delete file?")
            .setMessage("$name will be permanently deleted from this phone.")
            .setPositiveButton("Delete") { _, _ -> change("Could not delete") { contentResolver.delete(uri, null, null) } }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Runs a MediaStore change; it fails for files an earlier install of the app saved. */
    private fun change(failure: String, action: () -> Int) {
        if (runCatching(action).getOrDefault(0) == 0) toast(failure)
        showRecent()
    }

    private fun send(intent: Intent) {
        runCatching { startActivity(intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            .onFailure { toast("No app can open this file") }
    }

    private fun row(parent: LinearLayout, icon: Int, title: String, subtitle: String, action: () -> Unit): View {
        val view = layoutInflater.inflate(R.layout.row, parent, false)
        view.findViewById<ImageView>(R.id.icon).setImageDrawable(ContextCompat.getDrawable(ctx, icon))
        view.findViewById<TextView>(R.id.title).text = title
        view.findViewById<TextView>(R.id.subtitle).text = subtitle
        view.setOnClickListener { action() }
        parent.addView(view)
        return view
    }

}
