package com.vtoxi.streamqube

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.UserManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** WhatsApp and WhatsApp Business statuses: read directly with all-files access, else from granted .Statuses folders. */
object Statuses {
    data class Status(val uri: Uri, val name: String, val modified: Long) {
        val video get() = name.endsWith(".mp4", ignoreCase = true)
    }

    private val EXTENSIONS = setOf("jpg", "jpeg", "png", "mp4", "gif", "webp")
    val FOLDERS = listOf(
        "Android/media/com.whatsapp/WhatsApp/Media/.Statuses",
        "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/.Statuses",
        "WhatsApp/Media/.Statuses", "WhatsApp Business/Media/.Statuses" // before Android 11
    )
    private const val WORK = "status-autosave"

    fun prefs(context: Context) = context.getSharedPreferences("prism", Context.MODE_PRIVATE)

    /** Granted .Statuses trees; "tree" is the single one older versions kept. */
    fun trees(context: Context): Set<String> = prefs(context).run {
        getStringSet("trees", null).orEmpty() + listOfNotNull(getString("tree", null))
    }

    fun list(context: Context): List<Status> {
        val found = if (Storage.hasAccess(context)) FOLDERS.flatMap { dir ->
            File(Storage.root, dir).listFiles().orEmpty().map { Status(Uri.fromFile(it), it.name, it.lastModified()) }
        } else trees(context).flatMap { runCatching { listTree(context, Uri.parse(it)) }.getOrDefault(emptyList()) }
        return found.filter { it.name.substringAfterLast('.').lowercase() in EXTENSIONS }.sortedByDescending { it.modified }
    }

    private fun listTree(context: Context, tree: Uri): List<Status> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_LAST_MODIFIED)
        val found = mutableListOf<Status>()
        context.contentResolver.query(children, columns, null, null, null)?.use {
            while (it.moveToNext()) found += Status(DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)), it.getString(1), it.getLong(2))
        }
        return found
    }

    fun saved(context: Context): Set<String> = prefs(context).getStringSet("savedStatuses", null).orEmpty()

    fun save(context: Context, status: Status): Uri {
        val uri = context.contentResolver.openInputStream(status.uri)!!.use { saveToDownloads(context, status.name, it, "Statuses") }
        synchronized(this) { prefs(context).edit().putStringSet("savedStatuses", saved(context) + status.name).apply() }
        return uri
    }

    /** Saves every status not saved before; returns how many. */
    fun saveNew(context: Context): Int {
        val done = saved(context)
        return list(context).filter { it.name !in done }.count { runCatching { save(context, it) }.onFailure { Log.w("Statuses", it) }.isSuccess }
    }

    fun autoSave(context: Context) = prefs(context).getBoolean("statusAutoSave", false)

    /** Statuses last 24 hours; checking hourly keeps each one before it goes. */
    fun schedule(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("statusAutoSave", on).apply()
        val work = WorkManager.getInstance(context)
        if (on) work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<StatusWorker>(1, TimeUnit.HOURS).build())
        else work.cancelUniqueWork(WORK)
    }
}

class StatusWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        Statuses.saveNew(applicationContext)
        return Result.success()
    }
}

class StatusActivity : AppCompatActivity() {
    private val loader = Executors.newFixedThreadPool(3)
    private lateinit var grid: GridView
    private lateinit var info: TextView
    private var statuses = emptyList<Statuses.Status>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_status)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.menu.add("Save all").setOnMenuItemClickListener { saveAll(); true }
        toolbar.menu.add("Auto-save new statuses").apply {
            isCheckable = true
            isChecked = Statuses.autoSave(this@StatusActivity)
            setOnMenuItemClickListener {
                isChecked = !isChecked
                Statuses.schedule(this@StatusActivity, isChecked)
                Toast.makeText(this@StatusActivity, if (isChecked) "New statuses will be saved every hour" else "Auto-save off", Toast.LENGTH_SHORT).show()
                true
            }
        }
        info = findViewById(R.id.info)
        grid = findViewById(R.id.grid)
        grid.setOnItemClickListener { _, _, i, _ -> preview(statuses[i]) }
        findViewById<View>(R.id.pick).setOnClickListener {
            // first regular WhatsApp, then Business
            val folder = Statuses.FOLDERS[if (Statuses.trees(this).isEmpty()) 0 else 1]
            val hint = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$folder")
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(DocumentsContract.EXTRA_INITIAL_URI, hint), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        statuses = Statuses.list(this)
        val direct = Storage.hasAccess(this)
        info.text = listOfNotNull(
            when {
                statuses.isNotEmpty() -> "Tap one to preview and save"
                direct -> "No statuses yet. View some in WhatsApp first."
                else -> "View some statuses in WhatsApp, then choose its .Statuses folder (Android/media/com.whatsapp/WhatsApp/Media/.Statuses). Add WhatsApp Business the same way."
            },
            // Dual Messenger and Secure Folder run WhatsApp in another profile, which other apps cannot read
            if (otherProfiles()) "WhatsApp in Dual Messenger or Secure Folder keeps its statuses in a separate profile Android keeps private. Install StreamQube inside that profile to save those." else null
        ).joinToString("\n\n")
        findViewById<View>(R.id.pick).visibility = if (direct) View.GONE else View.VISIBLE
        (findViewById<View>(R.id.pick) as TextView).text = if (Statuses.trees(this).isEmpty()) "Choose .Statuses folder" else "Add another .Statuses folder"
        grid.adapter = Adapter(statuses)
    }

    private fun otherProfiles() = runCatching { getSystemService(UserManager::class.java).userProfiles.size > 1 }.getOrDefault(false)

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val tree = data?.data ?: return
        contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        Statuses.prefs(this).edit().putStringSet("trees", Statuses.trees(this) + tree.toString()).apply()
    }

    override fun onDestroy() {
        super.onDestroy()
        loader.shutdown()
    }

    private fun preview(status: Statuses.Status) {
        val view: View = if (status.video) VideoView(this).apply {
            setVideoURI(status.uri)
            setOnPreparedListener { it.isLooping = true; start() }
        } else ImageView(this).apply {
            adjustViewBounds = true
            loader.execute { thumbnail(status, 1080)?.let { post { setImageBitmap(it) } } }
        }
        MaterialAlertDialogBuilder(this)
            .setView(view)
            .setPositiveButton("Save") { _, _ -> save(status, share = false) }
            .setNeutralButton("Share") { _, _ -> save(status, share = true) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun save(status: Statuses.Status, share: Boolean) {
        loader.execute {
            val message = try {
                val uri = Statuses.save(this, status)
                if (share) runOnUiThread {
                    startActivity(Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType(if (status.video) "video/mp4" else "image/*")
                            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null
                    ))
                }
                "Saved to Download/StreamQube/Statuses"
            } catch (e: Exception) {
                Log.w("StatusActivity", "save ${status.name}", e)
                "Could not save: ${e.message}"
            }
            runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
        }
    }

    private fun saveAll() {
        loader.execute {
            val count = Statuses.saveNew(this)
            runOnUiThread { Toast.makeText(this, if (count == 0) "Nothing new to save" else "Saved $count to Download/StreamQube/Statuses", Toast.LENGTH_SHORT).show() }
        }
    }

    /** Video frames come from the file itself: the storage provider only makes thumbnails of images. */
    private fun thumbnail(status: Statuses.Status, size: Int): Bitmap? = runCatching {
        if (status.video) MediaMetadataRetriever().use {
            it.setDataSource(this, status.uri)
            it.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size, size)
        } else ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, status.uri)) { decoder, info, _ ->
            val scale = size.toFloat() / maxOf(info.size.width, info.size.height)
            if (scale < 1) decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
        }
    }.getOrNull()

    private inner class Adapter(val items: List<Statuses.Status>) : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val image = convertView as? ImageView ?: ImageView(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, parent.width / 3)
                scaleType = ImageView.ScaleType.CENTER_CROP
                foregroundGravity = Gravity.CENTER
            }
            val status = items[position]
            image.tag = status.uri
            image.setImageDrawable(null)
            image.contentDescription = status.name
            // a play badge so videos stand out from photos
            image.foreground = if (status.video) getDrawable(R.drawable.ic_play) else null
            loader.execute {
                val thumb = thumbnail(status, 360)
                image.post { if (image.tag == status.uri) image.setImageBitmap(thumb) }
            }
            return image
        }
    }
}
