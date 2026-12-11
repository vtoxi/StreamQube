package com.vtoxi.streamqube

import android.Manifest
import android.content.ContentUris
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.LruCache
import android.util.Size
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.ChipGroup
import java.util.concurrent.Executors

private data class Media(
    val uri: Uri, val name: String, val folder: String, val duration: Long, val size: Long,
    val added: Long, val video: Boolean
)

/** Every video and audio file on the phone, by type or folder, with search and sorting. */
class LibraryFragment : SelectScreen(R.layout.fragment_library) {
    private var all: List<Media> = emptyList()
    private var folder: String? = null
    private var query = ""
    private var sort = 0
    private var appOnly = false
    private var back: OnBackPressedCallback? = null
    private val loader = Executors.newFixedThreadPool(3)
    private val thumbnails = LruCache<Uri, Bitmap>(80)
    private val adapter = Adapter()

    private val permissions =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    private val askPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { reload() }

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) PlayQueue.play(ctx, listOf(uri to uri.lastPathSegment.orEmpty().substringAfterLast('/')), 0)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@LibraryFragment.adapter
        }
        findViewById<ChipGroup>(R.id.tabs).setOnCheckedStateChangeListener { _, _ ->
            clearSelection()
            folder = null
            refresh()
        }
        findViewById<EditText>(R.id.search).doAfterTextChanged {
            query = it.toString().trim()
            refresh()
        }
        val prefs = getSharedPreferences("prism", android.content.Context.MODE_PRIVATE)
        appOnly = prefs.getBoolean("appOnly", false)
        findViewById<View>(R.id.sort).setOnClickListener { anchor ->
            PopupMenu(ctx, anchor).apply {
                listOf("Newest", "Name", "Largest", "Longest").forEachIndexed { i, label -> menu.add(1, i, i, label) }
                menu.setGroupCheckable(1, true, true)
                menu.findItem(sort).isChecked = true
                val only = menu.add(2, 10, 10, "Only StreamQube files").setCheckable(true).setChecked(appOnly)
                val file = menu.add(2, 11, 11, "Open a file…")
                setOnMenuItemClickListener {
                    when (it) {
                        only -> {
                            appOnly = !appOnly
                            prefs.edit().putBoolean("appOnly", appOnly).apply()
                            folder = null
                            reload()
                        }
                        file -> pickFile.launch(arrayOf("video/*", "audio/*"))
                        else -> {
                            sort = it.itemId
                            refresh()
                        }
                    }
                    true
                }
                show()
            }
        }
        findViewById<View>(R.id.allow).setOnClickListener { askPermission.launch(permissions) }
        back = object : OnBackPressedCallback(folder != null) {
            override fun handleOnBackPressed() {
                folder = null
                refresh()
            }
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, back!!)
        setUpSelection()
        if (!allowed()) askPermission.launch(permissions)
    }

    override fun allKeys() = adapter.rows.map { it.key }
    override fun filesOf(key: String) =
        adapter.rows.firstOrNull { it.key == key }?.files.orEmpty().map { Picked(it.uri, it.name, mimeOf(it.name)) }
    override fun isGroup(key: String) = adapter.rows.firstOrNull { it.key == key }?.media == null
    override fun drawSelection() = adapter.notifyDataSetChanged()
    override fun filesChanged() = reload()

    override fun onResume() {
        super.onResume()
        reload()
    }

    override fun onDestroy() {
        super.onDestroy()
        loader.shutdown()
    }

    private fun allowed() = permissions.any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun reload() {
        findViewById<View>(R.id.allow).visibility = if (allowed() || appOnly) View.GONE else View.VISIBLE
        if (loader.isShutdown) return
        loader.execute {
            val found = query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true) +
                query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, false)
            runOnUiThread {
                all = found
                refresh()
            }
        }
    }

    /** Without permission this still returns the files StreamQube saved itself. */
    private fun query(collection: Uri, video: Boolean): List<Media> {
        val columns = arrayOf("_id", "_display_name", "relative_path", "duration", "_size", "date_added")
        val found = mutableListOf<Media>()
        runCatching {
            contentResolver.query(collection, columns, null, null, null)?.use {
                while (it.moveToNext()) {
                    found += Media(
                        ContentUris.withAppendedId(collection, it.getLong(0)), it.getString(1).orEmpty(),
                        it.getString(2).orEmpty().trimEnd('/'), it.getLong(3), it.getLong(4), it.getLong(5), video
                    )
                }
            }
        }
        return found
    }

    private fun refresh() {
        val tab = findViewById<ChipGroup>(R.id.tabs).checkedChipId
        val folders = tab == R.id.tabFolders && folder == null && query.isEmpty()
        val files = all.filter { !appOnly || isAppFolder(it.folder) }.filter {
            when {
                tab == R.id.tabVideos -> it.video
                tab == R.id.tabAudio -> !it.video
                else -> folder == null || it.folder == folder
            } && it.name.contains(query, ignoreCase = true)
        }.sortedWith(
            when (sort) {
                1 -> compareBy { it.name.lowercase() }
                2 -> compareByDescending { it.size }
                3 -> compareByDescending { it.duration }
                else -> compareByDescending { it.added }
            }
        )
        adapter.rows = if (folders) {
            files.groupBy { it.folder }.toSortedMap().map { (path, inside) ->
                Row((if (path.startsWith("Download/StreamQube/")) path.removePrefix("Download/StreamQube/") else path.substringAfterLast('/')).ifEmpty { "Phone storage" }, "${inside.size} files · $path", null, "folder:$path", inside) {
                    folder = path
                    refresh()
                }
            }
        } else {
            files.mapIndexed { i, file ->
                val details = listOf(
                    DateUtils.formatElapsedTime(file.duration / 1000), Formatter.formatShortFileSize(ctx, file.size)
                ).joinToString(" · ")
                Row(file.name, details, file, file.uri.toString(), listOf(file)) {
                    PlayQueue.play(ctx, files.map { it.uri to it.name }, i)
                }
            }
        }
        keepSelected(adapter.rows.map { it.key })
        adapter.notifyDataSetChanged()
        findViewById<View>(R.id.nothing).visibility = if (adapter.rows.isEmpty()) View.VISIBLE else View.GONE
        back?.isEnabled = folder != null
    }

    private class Row(val title: String, val subtitle: String, val media: Media?, val key: String, val files: List<Media>, val open: () -> Unit)

    private class Holder(view: View) : RecyclerView.ViewHolder(view)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        var rows: List<Row> = emptyList()

        override fun getItemCount() = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(layoutInflater.inflate(R.layout.row, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = rows[position]
            val view = holder.itemView
            view.findViewById<TextView>(R.id.title).text = row.title
            view.findViewById<TextView>(R.id.subtitle).text = row.subtitle
            view.setOnClickListener { if (selecting) toggle(row.key) else row.open() }
            view.setOnLongClickListener { toggle(row.key); true }
            showPicked(view, row.key in selected, false, Kind.OTHER)
            val icon = view.findViewById<ImageView>(R.id.icon)
            val side = (44 * resources.displayMetrics.density).toInt()
            icon.layoutParams = icon.layoutParams.apply { width = side; height = side }
            icon.setBackgroundResource(R.drawable.thumb)
            icon.clipToOutline = true
            val media = row.media
            icon.tag = media?.uri
            icon.scaleType = ImageView.ScaleType.CENTER
            icon.setImageResource(
                when {
                    media == null -> R.drawable.ic_folder
                    media.video -> R.drawable.ic_play
                    else -> R.drawable.ic_music
                }
            )
            if (media == null) return
            fun set(bitmap: Bitmap) {
                icon.scaleType = ImageView.ScaleType.CENTER_CROP
                icon.setImageBitmap(bitmap)
            }
            thumbnails.get(media.uri)?.let { return set(it) }
            loader.execute {
                val bitmap = runCatching { contentResolver.loadThumbnail(media.uri, Size(side, side), null) }.getOrNull()
                    ?: return@execute
                thumbnails.put(media.uri, bitmap)
                icon.post { if (icon.tag == media.uri) set(bitmap) }
            }
        }
    }
}
