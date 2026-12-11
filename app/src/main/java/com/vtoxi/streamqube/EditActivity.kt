package com.vtoxi.streamqube

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.io.File
import kotlin.concurrent.thread

/**
 * Video tools on a file: trim, compress, save the sound as MP3, make a GIF, remove the sound.
 * Results go to Download/StreamQube/Edited; the original is never changed.
 */
class EditActivity : AppCompatActivity() {
    private lateinit var source: File
    private var duration = 0L
    private var busy = false
    @Volatile private var cancelled = false
    private lateinit var status: TextView
    private lateinit var bar: LinearProgressIndicator
    private lateinit var cancel: View
    private lateinit var tools: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        source = File(intent.getStringExtra("path") ?: return finish())
        val pad = (16 * resources.displayMetrics.density).toInt()
        val toolbar = MaterialToolbar(this).apply {
            title = "Edit"
            subtitle = source.name
            setNavigationIcon(R.drawable.ic_back)
            navigationContentDescription = "Back"
            setNavigationOnClickListener { finish() }
        }
        status = TextView(this).apply { setPadding(pad, pad / 2, pad, pad / 2); text = "Reading the file…" }
        bar = LinearProgressIndicator(this).apply { visibility = View.GONE; setPadding(pad, 0, pad, 0) }
        cancel = MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = "Cancel"
            visibility = View.GONE
            setOnClickListener { cancelled = true }
        }
        tools = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        fun tool(label: String, icon: Int, action: () -> Unit) = tools.addView(MaterialButton(this).apply {
            text = label
            setIconResource(icon)
            setOnClickListener { if (!busy) action() }
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = pad / 2 })
        tool("Trim", R.drawable.ic_aspect) { askTrim() }
        tool("Compress", R.drawable.ic_download) { askCompress() }
        tool("Save sound as MP3", R.drawable.ic_music) { runTool("MP3", "mp3", listOf("-i", source.path, "-vn", "-c:a", "libmp3lame", "-q:a", "2")) }
        tool("Make a GIF", R.drawable.ic_image) { askGif() }
        tool("Remove the sound", R.drawable.ic_close) {
            runTool("Muted", source.extension.ifEmpty { "mp4" }, listOf("-i", source.path, "-c", "copy", "-an"))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(toolbar)
            addView(status)
            addView(bar)
            addView(cancel)
            addView(tools)
        })
        thread {
            val length = runCatching { Ffmpeg.duration(this, source.path) }.getOrDefault(0)
            runOnUiThread {
                duration = length
                status.text = if (length > 0) "Length ${clock(length)}. Results are saved to Download/StreamQube/Edited."
                else "Results are saved to Download/StreamQube/Edited."
            }
        }
    }

    private fun field(parent: LinearLayout, hint: String, value: String): EditText = EditText(this).apply {
        this.hint = hint
        setText(value)
        inputType = InputType.TYPE_CLASS_TEXT
        parent.addView(this)
    }

    private fun form(): LinearLayout {
        val pad = (24 * resources.displayMetrics.density).toInt()
        return LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
    }

    private fun askTrim() {
        val layout = form()
        val from = field(layout, "Start, such as 0:30", "0:00")
        val to = field(layout, "End, such as 1:45", clock(duration))
        val exact = CheckBox(this).apply { text = "Cut exactly (slower, re-encodes)" }
        layout.addView(exact)
        MaterialAlertDialogBuilder(this)
            .setTitle("Trim")
            .setView(layout)
            .setPositiveButton("Trim") { _, _ ->
                val start = parseClock(from.text.toString())
                val end = parseClock(to.text.toString())
                if (start == null || end == null || end <= start) return@setPositiveButton toast("Enter a start before the end")
                val range = listOf("-ss", secs(start), "-to", secs(end), "-i", source.path)
                // copying is instant but cuts at the nearest keyframe
                val codec = if (exact.isChecked) h264(28 - 5) + listOf("-c:a", "aac") else listOf("-c", "copy")
                runTool("Trim", source.extension.ifEmpty { "mp4" }, range + codec + listOf("-avoid_negative_ts", "make_zero"), end - start)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askCompress() {
        val sizes = listOf(720, 480, 360)
        MaterialAlertDialogBuilder(this)
            .setTitle("Compress to")
            .setItems(arrayOf("720p (good quality)", "480p (smaller)", "360p (smallest)")) { _, i ->
                runTool(
                    "${sizes[i]}p", "mp4",
                    listOf("-i", source.path, "-vf", "scale=-2:'min(${sizes[i]},ih)'") + h264(28) +
                        listOf("-c:a", "aac", "-b:a", "96k", "-movflags", "+faststart")
                )
            }
            .show()
    }

    private fun askGif() {
        val layout = form()
        val from = field(layout, "Start, such as 0:30", "0:00")
        val length = field(layout, "Seconds, up to 15", "5")
        MaterialAlertDialogBuilder(this)
            .setTitle("Make a GIF")
            .setView(layout)
            .setPositiveButton("Make") { _, _ ->
                val start = parseClock(from.text.toString()) ?: return@setPositiveButton toast("Enter a start time")
                val seconds = length.text.toString().toDoubleOrNull()?.coerceIn(0.5, 15.0) ?: 5.0
                runTool(
                    "GIF", "gif",
                    listOf(
                        "-ss", secs(start), "-t", secs((seconds * 1000).toLong()), "-i", source.path,
                        "-vf", "fps=12,scale=480:-1:flags=lanczos,split[a][b];[a]palettegen[p];[b][p]paletteuse", "-loop", "0"
                    ),
                    (seconds * 1000).toLong()
                )
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Seconds with a dot whatever the phone's language, as ffmpeg expects. */
    private fun secs(ms: Long) = String.format(java.util.Locale.US, "%.3f", ms / 1000.0)

    private fun h264(crf: Int) = listOf("-c:v", "libx264", "-preset", "veryfast", "-crf", "$crf", "-pix_fmt", "yuv420p")

    /** Runs one tool to a temporary file, then saves it beside the other StreamQube files. */
    private fun runTool(label: String, extension: String, args: List<String>, expected: Long = duration) {
        busy = true
        cancelled = false
        bar.visibility = View.VISIBLE
        bar.isIndeterminate = true
        cancel.visibility = View.VISIBLE
        status.text = "Working…"
        val out = File(cacheDir, "edit-${System.currentTimeMillis()}.$extension")
        val name = renamed("x.$extension", "${source.nameWithoutExtension} ($label)") ?: "edited.$extension"
        thread {
            val result = runCatching {
                try {
                    runWithFallback(args + out.path, expected)
                    out.inputStream().use { saveToDownloads(this, name, it, "Edited") }
                } finally {
                    out.delete()
                }
            }
            runOnUiThread {
                busy = false
                bar.visibility = View.GONE
                cancel.visibility = View.GONE
                status.text = result.fold({ "Saved $name to Download/StreamQube/Edited" }, { it.message ?: "Failed" })
            }
        }
    }

    /** Phones' ffmpeg builds differ; without x264 the plain MPEG-4 encoder is used instead. */
    private fun runWithFallback(args: List<String>, expected: Long) {
        val progress: (Int) -> Unit = { percent ->
            runOnUiThread {
                if (percent >= 0) {
                    if (bar.isIndeterminate) { bar.visibility = View.GONE; bar.isIndeterminate = false; bar.visibility = View.VISIBLE }
                    bar.setProgressCompat(percent, true)
                    status.text = "Working… $percent%"
                }
            }
        }
        try {
            Ffmpeg.run(this, args, expected, { cancelled }, progress)
        } catch (e: IllegalStateException) {
            if ("libx264" !in args || "Unknown encoder" !in e.message.orEmpty() && "libx264" !in e.message.orEmpty()) throw e
            val swapped = args.toMutableList()
            val at = swapped.indexOf("libx264")
            swapped[at] = "mpeg4"
            swapped.indexOf("-preset").takeIf { it >= 0 }?.let { i -> repeat(2) { swapped.removeAt(i) } }
            swapped.indexOf("-crf").takeIf { it >= 0 }?.let { i -> swapped[i] = "-q:v"; swapped[i + 1] = "5" }
            Ffmpeg.run(this, swapped, expected, { cancelled }, progress)
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    companion object {
        fun open(context: Context, file: File) =
            context.startActivity(Intent(context, EditActivity::class.java).putExtra("path", file.absolutePath))
    }
}
