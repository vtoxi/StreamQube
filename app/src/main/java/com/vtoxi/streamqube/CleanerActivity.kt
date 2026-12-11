package com.vtoxi.streamqube

import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.Executors

/** A fingerprint of a file from its size, start and end; equal for identical files. */
fun quickHash(file: File): String {
    val digest = MessageDigest.getInstance("MD5")
    RandomAccessFile(file, "r").use { input ->
        val buffer = ByteArray(64 * 1024)
        val first = input.read(buffer)
        if (first > 0) digest.update(buffer, 0, first)
        if (file.length() > buffer.size * 2) {
            input.seek(file.length() - buffer.size)
            val last = input.read(buffer)
            if (last > 0) digest.update(buffer, 0, last)
        }
    }
    digest.update(file.length().toString().toByteArray())
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** Finds duplicate copies and the largest files, and deletes the ones the user ticks. */
class CleanerActivity : AppCompatActivity() {
    private sealed class Row {
        class Header(val text: String) : Row()
        class Item(val file: File, val note: String) : Row()
    }

    private var rows: List<Row> = emptyList()
    private val chosen = LinkedHashSet<File>()
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var bar: LinearProgressIndicator
    private lateinit var delete: MaterialButton
    private val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 1 else 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val view = if (viewType == 1) TextView(parent.context).apply {
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
                val pad = (16 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad, pad, pad / 3)
            } else layoutInflater.inflate(R.layout.row, parent, false)
            return object : RecyclerView.ViewHolder(view) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Header -> (holder.itemView as TextView).text = row.text
                is Row.Item -> {
                    val view = holder.itemView
                    view.findViewById<TextView>(R.id.title).text = row.file.name
                    view.findViewById<TextView>(R.id.subtitle).text = row.note
                    bindThumbnail(view.findViewById(R.id.icon), row.file, kindOf(row.file), thumbs)
                    val toggle = view.findViewById<MaterialSwitch>(R.id.toggle)
                    toggle.visibility = View.VISIBLE
                    toggle.isChecked = row.file in chosen
                    view.setOnClickListener {
                        if (!chosen.remove(row.file)) chosen.add(row.file)
                        toggle.isChecked = row.file in chosen
                        showChosen()
                    }
                }
            }
        }
    }
    private val thumbs = Executors.newFixedThreadPool(2)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val toolbar = MaterialToolbar(this).apply {
            title = "Clean up"
            setNavigationIcon(R.drawable.ic_back)
            navigationContentDescription = "Back"
            setNavigationOnClickListener { finish() }
        }
        status = TextView(this).apply { setPadding(pad, 0, pad, pad / 2) }
        bar = LinearProgressIndicator(this).apply { isIndeterminate = true }
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@CleanerActivity)
            adapter = this@CleanerActivity.adapter
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        delete = MaterialButton(this).apply {
            isEnabled = false
            text = "Delete selected"
            setOnClickListener { confirmDelete() }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(toolbar)
            addView(status)
            addView(bar)
            addView(list)
            addView(delete, LinearLayout.LayoutParams(-1, -2).apply { setMargins(pad, pad / 2, pad, pad / 2) })
        })
        if (!Storage.hasAccess(this)) {
            status.text = "Allow access to all files to look for duplicates and large files."
            bar.visibility = View.GONE
            Storage.requestAccess(this)
        } else scan()
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.shutdownNow()
        thumbs.shutdownNow()
    }

    private fun scan() {
        status.text = "Looking through your storage…"
        worker.execute {
            val root = Storage.root
            val skip = setOf(File(root, "Android/data").path, File(root, "Android/obb").path, Vault.folder.path)
            val files = root.walkTopDown().maxDepth(14).onEnter { it.path !in skip }
                .filter { it.isFile && it.length() >= 100_000 }.toList()
            runOnUiThread { status.text = "Comparing ${files.size} files…" }
            // only files of equal size can be equal, so few are actually read
            val duplicates = files.groupBy { it.length() }.values.filter { it.size > 1 }
                .flatMap { same -> same.groupBy { runCatching { quickHash(it) }.getOrDefault(it.path) }.values.filter { it.size > 1 } }
                .sortedByDescending { group -> group.first().length() * (group.size - 1) }
            val large = files.filter { it.length() >= 50L * 1024 * 1024 }.sortedByDescending { it.length() }.take(60)
            val result = mutableListOf<Row>()
            val preselect = mutableSetOf<File>()
            val spare = duplicates.sumOf { it.first().length() * (it.size - 1) }
            if (duplicates.isNotEmpty()) {
                result += Row.Header("Duplicates · ${Formatter.formatShortFileSize(this, spare)} can be freed")
                duplicates.forEach { group ->
                    // the oldest copy is kept; the newer copies are ticked
                    val sorted = group.sortedBy { it.lastModified() }
                    sorted.forEachIndexed { i, file ->
                        result += Row.Item(file, (if (i == 0) "Original · " else "Copy · ") + describe(file))
                        if (i > 0) preselect += file
                    }
                }
            }
            if (large.isNotEmpty()) {
                result += Row.Header("Largest files")
                large.forEach { result += Row.Item(it, describe(it)) }
            }
            runOnUiThread {
                bar.visibility = View.GONE
                rows = result
                chosen.clear()
                chosen.addAll(preselect)
                adapter.notifyDataSetChanged()
                status.text = if (result.isEmpty()) "Nothing to clean: no duplicates or very large files."
                else "Copies are ticked for you. Check before deleting."
                showChosen()
            }
        }
    }

    private fun describe(file: File) = listOf(
        Formatter.formatShortFileSize(this, file.length()),
        DateUtils.getRelativeTimeSpanString(file.lastModified()).toString(),
        file.parent.orEmpty().removePrefix(Storage.root.path).ifEmpty { "/" }
    ).joinToString(" · ")

    private fun showChosen() {
        val size = chosen.sumOf { it.length() }
        delete.isEnabled = chosen.isNotEmpty()
        delete.text = if (chosen.isEmpty()) "Delete selected" else "Delete ${chosen.size} (${Formatter.formatShortFileSize(this, size)})"
    }

    private fun confirmDelete() {
        val files = chosen.toList()
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete ${files.size} files?")
            .setMessage("They will be permanently deleted from this phone.")
            .setPositiveButton("Delete") { _, _ ->
                worker.execute {
                    val deleted = files.filter { it.delete() }
                    Storage.rescan(this, *deleted.map { it.path }.toTypedArray())
                    runOnUiThread {
                        Toast.makeText(this, "Deleted ${deleted.size} of ${files.size}", Toast.LENGTH_SHORT).show()
                        rows = rows.filter { it !is Row.Item || it.file !in deleted }
                        chosen.removeAll(deleted.toSet())
                        adapter.notifyDataSetChanged()
                        showChosen()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
