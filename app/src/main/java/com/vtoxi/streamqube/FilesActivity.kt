package com.vtoxi.streamqube

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.StatFs
import android.provider.MediaStore
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.io.File
import java.util.concurrent.Executors

private val SORTS = listOf("Name", "Newest", "Largest", "Type")

/** Shortcuts on the start page: name and folder under the phone storage. */
private val PLACES = listOf(
    "Camera" to "DCIM/Camera", "Pictures" to "Pictures", "WhatsApp" to "Android/media/com.whatsapp/WhatsApp/Media",
    "Telegram" to "Telegram", "Documents" to "Documents",
)

/** Folders one tap away on the storage card. */
private val JUMPS = listOf(
    "Internal storage" to "", "Download" to "Download", "DCIM" to "DCIM", "Movies" to "Movies", "Music" to "Music",
    "StreamQube" to "Download/StreamQube",
)

/**
 * A file manager for the whole phone storage: browse, search, sort, copy, move, rename, delete, share,
 * hide in the vault and hide folders from the gallery. Videos and songs open in StreamQube's player.
 */
class FilesActivity : AppCompatActivity() {
    private sealed class Entry {
        class Place(val title: String, val subtitle: String, val icon: Int, val open: () -> Unit) : Entry()
        class Item(val file: File) : Entry()
        class Usage(val used: Long, val total: Long) : Entry()
    }

    private var folder: File? = null
    private var category: Kind? = null
    private var results: List<File>? = null
    private var entries: List<Entry> = emptyList()
    private val selected = LinkedHashSet<File>()
    private var sort = 0
    private var showHidden = false
    private var clipboard: List<File> = emptyList()
    private var cutting = false
    private var generation = 0
    private val loader = Executors.newSingleThreadExecutor()
    private val thumbs = Executors.newFixedThreadPool(3)
    private val adapter = Adapter()
    private lateinit var list: RecyclerView
    private lateinit var viewToggle: MenuItem
    private var grid = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_files)
        val prefs = getSharedPreferences("prism", MODE_PRIVATE)
        sort = prefs.getInt("filesSort", 0)
        showHidden = prefs.getBoolean("filesHidden", false)
        list = findViewById(R.id.files)
        list.layoutManager = gridManager(list) { !grid || entries.getOrNull(it) !is Entry.Item }
        list.adapter = adapter
        findViewById<MaterialToolbar>(R.id.toolbar).apply {
            setNavigationOnClickListener { if (selected.isEmpty()) finish() else goBack() }
            viewToggle = menu.add("Grid view").setOnMenuItemClickListener {
                grid = !grid
                prefs.edit().putBoolean("filesGrid", grid).apply()
                adapter.notifyDataSetChanged()
                showBars()
                true
            }
            viewToggle.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            menu.add(2, 0, 0, "Select all").setOnMenuItemClickListener {
                selected.addAll(entries.filterIsInstance<Entry.Item>().map { it.file })
                adapter.notifyDataSetChanged()
                showBars()
                true
            }.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            menu.add(1, 0, 0, "New folder").setOnMenuItemClickListener { newFolder(); true }
            menu.add(1, 0, 0, "Sort").setOnMenuItemClickListener { chooseSort(); true }
            menu.add(1, 0, 0, "Show hidden files").setCheckable(true).setChecked(showHidden).setOnMenuItemClickListener {
                showHidden = !showHidden
                it.isChecked = showHidden
                prefs.edit().putBoolean("filesHidden", showHidden).apply()
                load()
                true
            }
            menu.add(1, 0, 0, "Vault").setOnMenuItemClickListener { startActivity(Intent(this@FilesActivity, VaultActivity::class.java)); true }
            menu.add(1, 0, 0, "Find videos from other apps").setOnMenuItemClickListener {
                startActivity(Intent(this@FilesActivity, FindVideosActivity::class.java)); true
            }
        }
        val search = findViewById<EditText>(R.id.search)
        search.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                search(search.text.toString().trim())
                getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(search.windowToken, 0)
                true
            } else false
        }
        search.doAfterTextChanged { if (it.isNullOrEmpty() && results != null) { results = null; load() } }
        findViewById<View>(R.id.allowAccess).setOnClickListener { Storage.requestAccess(this) }
        findViewById<View>(R.id.pasteCancel).setOnClickListener { clipboard = emptyList(); showBars() }
        findViewById<View>(R.id.paste).setOnClickListener { paste() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
        intent.getStringExtra("path")?.let { folder = File(it) }
    }

    override fun onResume() {
        super.onResume()
        findViewById<View>(R.id.accessCard).visibility = if (Storage.hasAccess(this)) View.GONE else View.VISIBLE
        load()
    }

    override fun onDestroy() {
        super.onDestroy()
        loader.shutdownNow()
        thumbs.shutdownNow()
    }

    private fun goBack() {
        when {
            selected.isNotEmpty() -> { selected.clear(); showBars(); adapter.notifyDataSetChanged() }
            results != null -> { results = null; findViewById<EditText>(R.id.search).text.clear(); load() }
            category != null -> { category = null; load() }
            folder != null -> {
                val parent = folder?.parentFile
                folder = if (parent == null || folder == Storage.root) null else parent
                load()
            }
            else -> finish()
        }
    }

    private fun openFolder(file: File?) {
        folder = file
        category = null
        results = null
        selected.clear()
        load()
    }

    // region listing

    private fun load() {
        val request = ++generation
        val at = folder
        val kind = category
        val found = results
        showCrumbs()
        showBars()
        loader.execute {
            val items: List<Entry> = when {
                found != null -> sorted(found).map { Entry.Item(it) }
                kind != null -> sorted(byKind(kind)).map { Entry.Item(it) }
                at != null -> sorted(at.listFiles().orEmpty().filter { showHidden || !it.name.startsWith('.') }).map { Entry.Item(it) }
                else -> startPage()
            }
            val files = items.filterIsInstance<Entry.Item>()
            val prefs = getSharedPreferences("prism", MODE_PRIVATE)
            val asGrid = if (prefs.contains("filesGrid")) prefs.getBoolean("filesGrid", false) else mostlyPictures(files.map { kindOf(it.file) })
            runOnUiThread {
                if (request != generation) return@runOnUiThread
                entries = items
                grid = asGrid
                showBars()
                adapter.notifyDataSetChanged()
                list.scrollToPosition(0)
                val empty = findViewById<TextView>(R.id.filesEmpty)
                empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                empty.text = if (found != null) "Nothing found" else "This folder is empty"
            }
        }
    }

    private fun sorted(files: List<File>): List<File> {
        val order: Comparator<File> = when (sort) {
            1 -> compareByDescending { it.lastModified() }
            2 -> compareByDescending { if (it.isFile) it.length() else 0L }
            3 -> compareBy<File> { it.extension.lowercase() }.thenBy { it.name.lowercase() }
            else -> compareBy { it.name.lowercase() }
        }
        return files.sortedWith(compareByDescending<File> { it.isDirectory }.then(order))
    }

    private fun startPage(): List<Entry> {
        val stat = StatFs(Storage.root.absolutePath)
        val entries = mutableListOf<Entry>(Entry.Usage(stat.totalBytes - stat.availableBytes, stat.totalBytes))
        entries += Entry.Place("Phone storage", "Every folder", R.drawable.ic_folder) { openFolder(Storage.root) }
        listOf(
            Kind.VIDEO to "Videos", Kind.AUDIO to "Music and audio", Kind.IMAGE to "Pictures",
            Kind.DOCUMENT to "Documents", Kind.ARCHIVE to "Archives and APKs",
        ).forEach { (kind, title) ->
            entries += Entry.Place(title, "Everywhere on the phone", kindIcon(kind)) {
                category = kind
                folder = null
                load()
            }
        }
        PLACES.forEach { (title, path) ->
            val file = File(Storage.root, path)
            if (file.isDirectory) entries += Entry.Place(title, path, R.drawable.ic_folder) { openFolder(file) }
        }
        entries += Entry.Place("Vault", "Hidden, PIN-locked files", R.drawable.ic_lock) {
            startActivity(Intent(this, VaultActivity::class.java))
        }
        entries += Entry.Place("Find videos from other apps", "Including hidden folders", R.drawable.ic_play) {
            startActivity(Intent(this, FindVideosActivity::class.java))
        }
        entries += Entry.Place("Clean up", "Duplicate copies and the largest files", R.drawable.ic_close) {
            startActivity(Intent(this, CleanerActivity::class.java))
        }
        entries += Entry.Place("Wi-Fi transfer", "Send files to and from a computer", R.drawable.ic_web) {
            startActivity(Intent(this, TransferActivity::class.java))
        }
        return entries
    }

    /** Every file of a type, from Android's media index (which all-files access opens up). */
    private fun byKind(kind: Kind): List<File> {
        val found = mutableListOf<File>()
        @Suppress("DEPRECATION")
        val data = MediaStore.Files.FileColumns.DATA
        runCatching {
            contentResolver.query(MediaStore.Files.getContentUri("external"), arrayOf(data), null, null, null)?.use {
                while (it.moveToNext()) {
                    val path = it.getString(0) ?: continue
                    if (kindOf(path.substringAfterLast('/')) == kind) found += File(path)
                }
            }
        }
        return found.filter { it.isFile && (showHidden || "/." !in it.absolutePath) }
    }

    private fun search(words: String) {
        if (words.isEmpty()) return
        val start = folder ?: Storage.root
        toast("Searching…")
        val request = ++generation
        loader.execute {
            val found = start.walkTopDown().maxDepth(12)
                .onEnter { showHidden || !it.name.startsWith('.') || it == start }
                .filter { it != start && it.name.contains(words, ignoreCase = true) }
                .take(500).toList()
            runOnUiThread {
                if (request != generation) return@runOnUiThread
                results = found
                load()
            }
        }
    }

    private fun showCrumbs() {
        val crumbs = findViewById<LinearLayout>(R.id.crumbs)
        crumbs.removeAllViews()
        fun crumb(label: String, action: () -> Unit) {
            if (crumbs.childCount > 0) crumbs.addView(TextView(this).apply { text = "›"; setPadding(6, 0, 6, 0) })
            crumbs.addView(Chip(this).apply {
                text = label
                setOnClickListener { action() }
            })
        }
        crumb("Home") { openFolder(null) }
        val at = folder
        when {
            results != null -> crumb("Search results") {}
            category != null -> crumb(categoryTitle(category!!)) {}
        }
        if (at != null && results == null) {
            val parts = mutableListOf<File>()
            var f: File? = at
            while (f != null) {
                parts.add(0, f)
                if (f == Storage.root) break
                f = f.parentFile
            }
            parts.forEach { part -> crumb(if (part == Storage.root) "Phone" else part.name) { openFolder(part) } }
        }
        findViewById<HorizontalScrollView>(R.id.crumbScroll).post {
            findViewById<HorizontalScrollView>(R.id.crumbScroll).fullScroll(View.FOCUS_RIGHT)
        }
    }

    private fun categoryTitle(kind: Kind) = when (kind) {
        Kind.VIDEO -> "Videos"
        Kind.AUDIO -> "Audio"
        Kind.IMAGE -> "Pictures"
        Kind.DOCUMENT -> "Documents"
        Kind.ARCHIVE -> "Archives"
        else -> "Files"
    }

    // endregion

    // region opening

    private fun open(file: File) {
        if (file.isDirectory) return openFolder(file)
        when (kindOf(file)) {
            Kind.VIDEO, Kind.AUDIO -> {
                val media = entries.filterIsInstance<Entry.Item>().map { it.file }
                    .filter { kindOf(it) == Kind.VIDEO || kindOf(it) == Kind.AUDIO }
                PlayQueue.play(this, media.map { Uri.fromFile(it) to it.name }, media.indexOf(file).coerceAtLeast(0))
            }
            else -> if (file.extension.equals("zip", true)) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(file.name)
                    .setItems(arrayOf("Extract here", "Open with another app")) { _, i ->
                        if (i == 0) extract(file) else openWith(file, chooser = true)
                    }
                    .show()
            } else openWith(file, chooser = false)
        }
    }

    private fun extract(file: File) = runJob("Extracting") { progress ->
        val folder = Zips.extract(file, progress)
        Storage.rescan(this, *Storage.allPaths(folder).toTypedArray())
        "Extracted to ${folder.name}"
    }

    private fun openWith(file: File, chooser: Boolean) {
        val mime = if (file.extension.equals("apk", true)) "application/vnd.android.package-archive" else mimeOf(file.name)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Storage.shareUri(this, file), mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(if (chooser) Intent.createChooser(intent, null) else intent) }
            .onFailure { toast("No app can open this file") }
    }

    private fun share(files: List<File>) {
        val uris = ArrayList(files.filter { it.isFile }.map { Storage.shareUri(this, it) })
        if (uris.isEmpty()) return toast("Folders cannot be shared")
        val intent = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]).setType(mimeOf(files[0].name))
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris).setType("*/*")
        intent.clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(Intent.createChooser(intent, null)) }
    }

    // endregion

    // region selection and actions

    private fun toggle(file: File) {
        if (!selected.remove(file)) selected.add(file)
        adapter.notifyDataSetChanged()
        showBars()
    }

    private fun showBars() {
        val bar = findViewById<LinearLayout>(R.id.selectBar)
        bar.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        val paste = findViewById<View>(R.id.pasteBar)
        val canPaste = clipboard.isNotEmpty() && folder != null && selected.isEmpty()
        paste.visibility = if (canPaste) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.pasteText).text =
            "${if (cutting) "Move" else "Copy"} ${clipboard.size} item${if (clipboard.size == 1) "" else "s"}"
        val selecting = selected.isNotEmpty()
        findViewById<MaterialToolbar>(R.id.toolbar).apply {
            title = if (selecting) "${selected.size} selected" else "Files"
            setNavigationIcon(if (selecting) R.drawable.ic_close else R.drawable.ic_back)
            navigationContentDescription = if (selecting) "Cancel selection" else "Back"
            menu.setGroupVisible(1, !selecting)
            menu.setGroupVisible(2, selecting)
        }
        viewToggle.isVisible = !selecting && entries.any { it is Entry.Item }
        viewToggle.setIcon(if (grid) R.drawable.ic_list else R.drawable.ic_tools)
        viewToggle.title = if (grid) "List view" else "Grid view"
        if (selected.isEmpty()) return
        val chosen = selected.toList()
        fillSelectBar(bar, listOf(
            BarAction("Share", R.drawable.ic_share) { share(chosen) },
            BarAction("Vault", R.drawable.ic_lock) { toVault(chosen) },
            BarAction("Copy", R.drawable.ic_copy) { clipboard = chosen; cutting = false; clearSelection() },
            BarAction("Move", R.drawable.ic_move) { clipboard = chosen; cutting = true; clearSelection() },
            BarAction("Delete", R.drawable.ic_delete) { confirmDelete(chosen) },
            BarAction("More", R.drawable.ic_more) { moreActions(chosen) },
        ))
    }

    private fun clearSelection() {
        selected.clear()
        adapter.notifyDataSetChanged()
        showBars()
        if (clipboard.isNotEmpty() && folder == null) toast("Open the folder to paste into")
    }

    private fun moreActions(files: List<File>) {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (files.size == 1) actions += "Rename" to { rename(files[0]) }
        actions += "Compress to ZIP" to {
            val at = files[0].parentFile ?: Storage.root
            val name = if (files.size == 1) files[0].nameWithoutExtension else at.name.ifEmpty { "Archive" }
            runJob("Compressing") { progress ->
                val target = Storage.freeName(at, "$name.zip")
                Zips.compress(files, target, progress)
                Storage.rescan(this, target.path)
                "Saved ${target.name}"
            }
        }
        if (files.size == 1 && files[0].extension.equals("zip", true)) actions += "Extract here" to { extract(files[0]) }
        if (files.size == 1 && files[0].isFile) actions += "Open with" to { openWith(files[0], chooser = true) }
        if (files.size == 1 && kindOf(files[0]) in setOf(Kind.VIDEO, Kind.AUDIO)) actions += "Edit (trim, compress, GIF…)" to { EditActivity.open(this, files[0]) }
        if (files.size == 1 && files[0].isDirectory) {
            val nomedia = File(files[0], ".nomedia")
            actions += (if (nomedia.exists()) "Show in gallery again" else "Hide from gallery") to { toggleGallery(files[0]) }
        }
        actions += "Details" to { details(files) }
        MaterialAlertDialogBuilder(this)
            .setItems(actions.map { it.first }.toTypedArray()) { _, i -> actions[i].second() }
            .show()
    }

    private fun toVault(files: List<File>) {
        val plain = files.filter { it.isFile }
        if (plain.isEmpty()) return toast("Choose files, not folders")
        MaterialAlertDialogBuilder(this)
            .setTitle("Move ${plain.size} to the vault?")
            .setMessage("They disappear from the gallery and other apps, and open only in StreamQube after your PIN.")
            .setPositiveButton("Move") { _, _ ->
                runJob("Moving to vault") { Vault.hide(this, plain).let { "$it moved to the vault" } }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDelete(files: List<File>) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete ${if (files.size == 1) files[0].name else "${files.size} items"}?")
            .setMessage("This cannot be undone.")
            .setPositiveButton("Delete") { _, _ ->
                runJob("Deleting") {
                    val paths = files.flatMap { Storage.allPaths(it) }
                    val deleted = files.count { it.deleteRecursively() }
                    Storage.rescan(this, *paths.toTypedArray())
                    "Deleted $deleted of ${files.size}"
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun paste() {
        val target = folder ?: return
        val items = clipboard
        val move = cutting
        clipboard = emptyList()
        runJob(if (move) "Moving" else "Copying") { progress ->
            var done = 0
            items.forEach { source ->
                if (!source.exists()) return@forEach
                if (target.absolutePath.startsWith(source.absolutePath + "/") || target == source) return@forEach
                val old = Storage.allPaths(source)
                val result = if (move) Storage.move(source, target, progress) else Storage.copy(source, target, progress)
                Storage.rescan(this, *(Storage.allPaths(result) + if (move) old else emptyList()).toTypedArray())
                done++
            }
            "${if (move) "Moved" else "Copied"} $done"
        }
    }

    private fun rename(file: File) {
        val input = EditText(this).apply { setText(file.name); setSelection(0, file.nameWithoutExtension.length.coerceAtMost(file.name.length)) }
        val margin = (24 * resources.displayMetrics.density).toInt()
        MaterialAlertDialogBuilder(this)
            .setTitle("Rename")
            .setView(FrameLayout(this).apply { setPadding(margin, 0, margin, 0); addView(input) })
            .setPositiveButton("Rename") { _, _ ->
                val name = input.text.toString().trim().replace(Regex("""[\\/:*?"<>|]"""), "_")
                if (name.isEmpty() || name == file.name) return@setPositiveButton
                val target = File(file.parentFile, name)
                if (target.exists()) return@setPositiveButton toast("That name is taken")
                runJob(null) {
                    val old = Storage.allPaths(file)
                    check(file.renameTo(target)) { "Could not rename" }
                    Storage.rescan(this, *(old + Storage.allPaths(target)).toTypedArray())
                    "Renamed"
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun newFolder() {
        val at = folder ?: return toast("Open a folder first")
        val input = EditText(this).apply { hint = "Folder name" }
        val margin = (24 * resources.displayMetrics.density).toInt()
        MaterialAlertDialogBuilder(this)
            .setTitle("New folder")
            .setView(FrameLayout(this).apply { setPadding(margin, 0, margin, 0); addView(input) })
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim().replace(Regex("""[\\/:*?"<>|]"""), "_")
                if (name.isEmpty()) return@setPositiveButton
                if (!File(at, name).mkdirs()) toast("Could not create it") else load()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toggleGallery(dir: File) {
        val nomedia = File(dir, ".nomedia")
        runJob(null) {
            val hiding = !nomedia.exists()
            if (hiding) nomedia.createNewFile() else nomedia.delete()
            Storage.rescan(this, *Storage.allPaths(dir).toTypedArray())
            if (hiding) "Hidden from the gallery" else "Shown in the gallery again"
        }
    }

    private fun details(files: List<File>) {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (files.size == 1) files[0].name else "${files.size} items")
            .setMessage("Measuring…")
            .setPositiveButton("Close", null)
            .show()
        loader.execute {
            val size = files.sumOf { Storage.folderSize(it) }
            val count = files.sumOf { f -> if (f.isFile) 1 else f.walkTopDown().maxDepth(30).count { it.isFile } }
            val text = buildString {
                if (files.size == 1) appendLine("Where: ${files[0].parent}")
                appendLine("Size: ${Formatter.formatFileSize(this@FilesActivity, size)}")
                if (files.any { it.isDirectory }) appendLine("Files inside: $count")
                if (files.size == 1) append("Changed: ${DateUtils.formatDateTime(this@FilesActivity, files[0].lastModified(),
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR)}")
            }
            runOnUiThread { dialog.setMessage(text) }
        }
    }

    /** Runs a file job off the main thread with a progress dialog, then refreshes the list. */
    private fun runJob(title: String?, job: (progress: (String) -> Unit) -> String) {
        selected.clear()
        showBars()
        val bar = LinearProgressIndicator(this).apply { isIndeterminate = true }
        val message = TextView(this).apply { maxLines = 1 }
        val margin = (24 * resources.displayMetrics.density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(margin, margin / 2, margin, 0)
            addView(message)
            addView(bar)
        }
        val dialog: AlertDialog? = title?.let {
            MaterialAlertDialogBuilder(this).setTitle(it).setView(content).setCancelable(false).show()
        }
        loader.execute {
            val result = runCatching { job { name -> runOnUiThread { message.text = name } } }
            runOnUiThread {
                dialog?.dismiss()
                toast(result.getOrElse { "Failed: ${it.message}" })
                load()
            }
        }
    }

    private fun chooseSort() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Sort by")
            .setSingleChoiceItems(SORTS.toTypedArray(), sort) { dialog, i ->
                sort = i
                getSharedPreferences("prism", MODE_PRIVATE).edit().putInt("filesSort", i).apply()
                dialog.dismiss()
                load()
            }
            .show()
    }

    // endregion

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private class Holder(view: View) : RecyclerView.ViewHolder(view)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = entries.size

        override fun getItemViewType(position: Int) = when (entries[position]) {
            is Entry.Usage -> 1
            is Entry.Item -> if (grid) 2 else 0
            else -> 0
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            if (viewType == 1) return Holder(storageCard(parent))
            return Holder(layoutInflater.inflate(if (viewType == 2) R.layout.tile else R.layout.row, parent, false))
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val view = holder.itemView
            when (val entry = entries[position]) {
                is Entry.Usage -> {
                    view.findViewById<TextView>(R.id.title).text =
                        "${Formatter.formatShortFileSize(this@FilesActivity, entry.used)} used of " +
                            Formatter.formatShortFileSize(this@FilesActivity, entry.total)
                    view.findViewById<LinearProgressIndicator>(R.id.storageBar).progress =
                        if (entry.total > 0) (entry.used * 100 / entry.total).toInt() else 0
                }
                is Entry.Place -> {
                    view.findViewById<TextView>(R.id.title).text = entry.title
                    view.findViewById<TextView>(R.id.subtitle).text = entry.subtitle
                    val icon = view.findViewById<ImageView>(R.id.icon)
                    icon.tag = null
                    icon.background = null
                    icon.foreground = null
                    icon.scaleType = ImageView.ScaleType.CENTER
                    icon.setImageResource(entry.icon)
                    view.setBackgroundResource(android.R.color.transparent)
                    view.setOnClickListener { entry.open() }
                    view.setOnLongClickListener(null)
                }
                is Entry.Item -> bindFile(view, entry.file)
            }
        }

        private fun bindFile(view: View, file: File) {
            val kind = kindOf(file)
            view.findViewById<TextView>(R.id.title).text = file.name
            view.findViewById<TextView?>(R.id.subtitle)?.text = if (file.isDirectory) {
                val count = file.list()?.size ?: 0
                "$count item${if (count == 1) "" else "s"} · " + DateUtils.getRelativeTimeSpanString(file.lastModified())
            } else {
                Formatter.formatShortFileSize(this@FilesActivity, file.length()) + " · " +
                    DateUtils.getRelativeTimeSpanString(file.lastModified()) +
                    if (results != null || category != null) " · ${file.parent?.removePrefix(Storage.root.absolutePath)}" else ""
            }
            bindThumbnail(view.findViewById(R.id.icon), file, kind, thumbs, if (grid) tileSide(list) else 0)
            showPicked(view, file in selected, grid, kind)
            view.setOnClickListener { if (selected.isNotEmpty()) toggle(file) else open(file) }
            view.setOnLongClickListener { toggle(file); true }
        }
    }

    private fun storageCard(parent: ViewGroup): View {
        val pad = (16 * resources.displayMetrics.density).toInt()
        return com.google.android.material.card.MaterialCardView(this).apply {
            layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(pad * 3 / 4, pad / 2, pad * 3 / 4, pad / 2) }
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad, pad, pad)
                gravity = Gravity.START
                addView(TextView(context).apply {
                    id = R.id.title
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
                })
                addView(LinearProgressIndicator(context).apply {
                    id = R.id.storageBar
                    trackThickness = (8 * resources.displayMetrics.density).toInt()
                    trackCornerRadius = (4 * resources.displayMetrics.density).toInt()
                    setPadding(0, pad / 2, 0, 0)
                })
                addView(HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled = false
                    setPadding(0, pad / 2, 0, 0)
                    addView(ChipGroup(context).apply {
                        isSingleLine = true
                        JUMPS.forEach { (name, path) ->
                            val target = File(Storage.root, path)
                            if (target.isDirectory) addView(Chip(context).apply {
                                text = name
                                setOnClickListener { openFolder(if (path.isEmpty()) Storage.root else target) }
                            })
                        }
                    })
                })
            })
        }
    }
}
