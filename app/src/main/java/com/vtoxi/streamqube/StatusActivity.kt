package com.vtoxi.streamqube

import android.content.Intent
import android.graphics.Point
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import java.util.concurrent.Executors

/** Lists WhatsApp's .Statuses folder (granted by the user) and saves the tapped item. */
class StatusActivity : AppCompatActivity() {
    private data class Status(val uri: Uri, val name: String, val modified: Long)

    private val loader = Executors.newFixedThreadPool(3)
    private val prefs by lazy { getSharedPreferences("prism", MODE_PRIVATE) }
    private lateinit var grid: GridView
    private lateinit var info: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_status)
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }
        info = findViewById(R.id.info)
        grid = findViewById(R.id.grid)
        findViewById<View>(R.id.pick).setOnClickListener {
            val hint = DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents",
                "primary:Android/media/com.whatsapp/WhatsApp/Media/.Statuses"
            )
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(DocumentsContract.EXTRA_INITIAL_URI, hint), 1
            )
        }
    }

    override fun onResume() {
        super.onResume()
        val statuses = try {
            prefs.getString("tree", null)?.let { list(Uri.parse(it)) }.orEmpty()
        } catch (e: Exception) {
            emptyList() // permission revoked or folder gone
        }
        info.text = if (statuses.isEmpty())
            "View some statuses in WhatsApp, then choose Android/media/com.whatsapp/WhatsApp/Media/.Statuses"
        else "Tap one to save it"
        findViewById<View>(R.id.pick).visibility = if (statuses.isEmpty()) View.VISIBLE else View.GONE
        grid.adapter = Adapter(statuses)
        grid.setOnItemClickListener { _, _, i, _ -> save(statuses[i]) }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val tree = data?.data ?: return
        contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.edit().putString("tree", tree.toString()).apply()
    }

    override fun onDestroy() {
        super.onDestroy()
        loader.shutdown()
    }

    private fun list(tree: Uri): List<Status> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_LAST_MODIFIED)
        val found = mutableListOf<Status>()
        contentResolver.query(children, columns, null, null, null)?.use {
            while (it.moveToNext()) {
                val name = it.getString(1)
                if (name.substringAfterLast('.').lowercase() !in listOf("jpg", "jpeg", "png", "mp4", "gif")) continue
                found += Status(DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)), name, it.getLong(2))
            }
        }
        return found.sortedByDescending { it.modified }
    }

    private fun save(status: Status) {
        loader.execute {
            val message = try {
                contentResolver.openInputStream(status.uri)!!.use { saveToDownloads(this, status.name, it, "Statuses") }
                "Saved to Download/StreamQube/Statuses"
            } catch (e: Exception) {
                "Could not save: ${e.message}"
            }
            runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
        }
    }

    private inner class Adapter(val items: List<Status>) : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val image = convertView as? ImageView ?: ImageView(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, parent.width / 3)
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            val status = items[position]
            image.tag = status.uri
            image.setImageDrawable(null)
            image.contentDescription = status.name
            loader.execute {
                val thumb = runCatching {
                    DocumentsContract.getDocumentThumbnail(contentResolver, status.uri, Point(360, 360), null)
                }.getOrNull()
                image.post { if (image.tag == status.uri) image.setImageBitmap(thumb) }
            }
            return image
        }
    }
}
