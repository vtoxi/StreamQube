package com.vtoxi.streamqube

import android.app.Activity
import android.content.ClipData
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.text.format.DateUtils
import android.text.format.Formatter
import android.widget.EditText
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import java.io.File
import kotlin.concurrent.thread

/** A file the phone's media index lists. */
class Picked(val uri: Uri, val name: String, val mime: String)

/** A tab whose items can be selected by long-press, then deleted, shared or moved to the vault together. */
abstract class SelectScreen(layout: Int) : Screen(layout) {
    /** Keys of the selected items, so a selection outlives a refreshed list. */
    protected val selected = LinkedHashSet<String>()
    protected val selecting get() = selected.isNotEmpty()

    /** Every item on screen. */
    protected abstract fun allKeys(): List<String>

    /** One file, or all those in a folder or multi-item download. */
    protected abstract fun filesOf(key: String): List<Picked>

    /** Whether the item stands for a folder or group rather than one file. */
    protected abstract fun isGroup(key: String): Boolean

    /** Redraws which items are selected. */
    protected abstract fun drawSelection()

    /** Reads the files again after some were deleted, moved or renamed. */
    protected abstract fun filesChanged()

    private val main get() = activity as? MainActivity

    private val leave = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = clearSelection()
    }

    /** Call last in onViewCreated, so that Back leaves the selection before it does anything else. */
    protected fun setUpSelection() = requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, leave)

    override fun onDestroyView() {
        selected.clear()
        leave.isEnabled = false
        main?.hideSelection()
        super.onDestroyView()
    }

    protected fun toggle(key: String) {
        if (!selected.remove(key)) selected.add(key)
        showSelection()
    }

    protected fun clearSelection() {
        if (!selecting) return
        selected.clear()
        showSelection()
    }

    /** Drops items that are no longer listed. */
    protected fun keepSelected(keys: Collection<String>) {
        if (selected.retainAll(keys.toSet())) showSelection()
    }

    private fun showSelection() {
        leave.isEnabled = selecting
        drawSelection()
        if (!selecting) return main?.hideSelection() ?: Unit
        val files = selected.flatMap(::filesOf).distinctBy { it.uri }
        val groups = selected.any(::isGroup)
        val actions = mutableListOf(
            BarAction("Delete", R.drawable.ic_delete) { confirmDelete(files) },
            BarAction("Share", R.drawable.ic_share) { shareFiles(files) },
        )
        if (!groups) actions += BarAction("Vault", R.drawable.ic_lock) { toVault(files) }
        if (files.size == 1 && !groups) actions += BarAction("More", R.drawable.ic_more) { more(files[0]) }
        main?.showSelection(selected.size, actions, ::clearSelection) {
            selected.addAll(allKeys())
            showSelection()
        }
    }

    // region actions

    private fun more(file: Picked) {
        val actions = mutableListOf<Pair<String, () -> Unit>>("Rename" to { rename(file) }, "Open with" to { openWith(file) })
        if (file.mime.startsWith("video") || file.mime.startsWith("audio")) actions += "Edit (trim, compress, GIF…)" to { edit(file) }
        actions += "Details" to { details(file) }
        MaterialAlertDialogBuilder(ctx)
            .setItems(actions.map { it.first }.toTypedArray()) { _, i -> actions[i].second() }
            .show()
    }

    private fun shareFiles(files: List<Picked>) {
        val uris = ArrayList(files.map { it.uri })
        if (uris.isEmpty()) return
        val share = if (uris.size == 1) Intent(Intent.ACTION_SEND).setType(files[0].mime).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        // the read grant travels with the clip data
        share.clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(Intent.createChooser(share, null)) }.onFailure { toast("Could not share") }
    }

    private fun openWith(file: Picked) {
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(file.uri, file.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(Intent.createChooser(view, null)) }.onFailure { toast("No app can open this file") }
    }

    /** True with all-files access; otherwise asks for it. */
    private fun canReachFiles(): Boolean {
        if (Storage.hasAccess(ctx)) return true
        toast("Allow access to all files first")
        Storage.requestAccess(requireActivity())
        return false
    }

    private fun edit(file: Picked) {
        if (!canReachFiles()) return
        val real = realFile(file.uri) ?: return toast("Could not find the file")
        clearSelection()
        EditActivity.open(ctx, real)
    }

    private fun rename(file: Picked) {
        val input = EditText(ctx).apply { setText(file.name.substringBeforeLast('.')); maxLines = 3 }
        val margin = (24 * resources.displayMetrics.density).toInt()
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Rename")
            .setView(FrameLayout(ctx).apply { setPadding(margin, 0, margin, 0); addView(input) })
            .setPositiveButton("Rename") { _, _ ->
                val name = renamed(file.name, input.text.toString()) ?: return@setPositiveButton toast("Enter a name")
                val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name) }
                if (runCatching { contentResolver.update(file.uri, values, null, null) }.getOrDefault(0) == 0) toast("Could not rename")
                clearSelection()
                filesChanged()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun details(file: Picked) {
        val real = realFile(file.uri) ?: return toast("Could not find the file")
        MaterialAlertDialogBuilder(ctx)
            .setTitle(file.name)
            .setMessage(
                "Where: ${real.parent}\nSize: ${Formatter.formatFileSize(ctx, real.length())}\nChanged: " +
                    DateUtils.formatDateTime(
                        ctx, real.lastModified(),
                        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR
                    )
            )
            .setPositiveButton("Close", null)
            .show()
    }

    private fun toVault(files: List<Picked>) {
        if (!canReachFiles()) return
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Move ${files.size} to the vault?")
            .setMessage("They disappear from the gallery and other apps, and open only in StreamQube after your PIN.")
            .setPositiveButton("Move") { _, _ ->
                clearSelection()
                val app = applicationContext
                thread {
                    val moved = runCatching { Vault.hide(app, files.mapNotNull { realFile(it.uri) }) }.getOrDefault(0)
                    runOnUiThread {
                        say("$moved moved to the vault")
                        filesChanged()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // endregion

    // region deleting

    /** A file Android wants the user to confirm, and the addresses history may know it by. */
    private class Waiting(val uri: Uri, val known: List<String>)

    private var waiting: List<Waiting> = emptyList()
    private var deletedSoFar = 0

    private val askAndroid = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val agreed = result.resultCode == Activity.RESULT_OK
        if (agreed) waiting.forEach { forget(it.known) }
        deleted(deletedSoFar + if (agreed) waiting.size else 0, if (agreed) 0 else waiting.size)
        waiting = emptyList()
    }

    private fun confirmDelete(files: List<Picked>) {
        if (files.isEmpty()) return
        MaterialAlertDialogBuilder(ctx)
            .setTitle(if (files.size == 1) "Delete ${files[0].name}?" else "Delete ${files.size} files?")
            .setMessage("This cannot be undone.")
            .setPositiveButton("Delete") { _, _ -> delete(files) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun delete(files: List<Picked>) {
        clearSelection()
        val app = applicationContext
        val reach = Storage.hasAccess(app)
        thread {
            var done = 0
            val refused = mutableListOf<Waiting>()
            files.forEach { file ->
                val real = realFile(file.uri)
                val known = addresses(file.uri, real)
                // Android refuses files that another app, or an earlier install of this one, saved
                val gone = runCatching { contentResolver.delete(file.uri, null, null) > 0 }.getOrDefault(false) ||
                    reach && real != null && real.delete().also { if (it) Storage.rescan(app, real.absolutePath) }
                if (gone) {
                    done++
                    forget(known)
                    real?.parentFile?.let(::removeEmptyGroup)
                } else refused += Waiting(mediaUri(file), known)
            }
            runOnUiThread {
                val asked = refused.isNotEmpty() && Build.VERSION.SDK_INT >= 30 && runCatching {
                    val request = MediaStore.createDeleteRequest(contentResolver, refused.map { it.uri })
                    waiting = refused
                    deletedSoFar = done
                    askAndroid.launch(IntentSenderRequest.Builder(request.intentSender).build())
                }.isSuccess
                if (!asked) deleted(done, refused.size)
            }
        }
    }

    private fun deleted(count: Int, failed: Int) {
        if (view == null) return
        say(if (failed == 0) "$count deleted" else "$count deleted, $failed not deleted")
        filesChanged()
    }

    private fun say(message: String) =
        main?.let { Snackbar.make(it.findViewById(R.id.content), message, Snackbar.LENGTH_SHORT).setAnchorView(R.id.nav).show() }

    /** Where the file really is. Guessing from its folder and name could hit a namesake on another storage card. */
    private fun realFile(uri: Uri): File? = runCatching {
        @Suppress("DEPRECATION")
        contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0)?.let(::File) else null
        }
    }.getOrNull()

    /** Android's own delete question takes only video, audio and picture addresses; the number is the same in each. */
    private fun mediaUri(file: Picked): Uri {
        val collection = when {
            file.mime.startsWith("video") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            file.mime.startsWith("audio") -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            file.mime.startsWith("image") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else -> return file.uri
        }
        return ContentUris.withAppendedId(collection, ContentUris.parseId(file.uri))
    }

    /** Every address the same file is played by: from Downloads, the Library or the file manager. */
    private fun addresses(uri: Uri, file: File?): List<String> {
        val id = ContentUris.parseId(uri)
        return listOf(
            MediaStore.Files.getContentUri("external"), MediaStore.Downloads.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        ).map { ContentUris.withAppendedId(it, id).toString() } + listOfNotNull(file?.let { Uri.fromFile(it).toString() })
    }

    private fun forget(known: List<String>) = known.forEach {
        Saved.remove(applicationContext, "history", it)
        Resume.forget(applicationContext, it)
    }

    /** Download/StreamQube/<category>/<group>/ goes with its last file. A folder that is not empty refuses to be deleted. */
    private fun removeEmptyGroup(folder: File) {
        val path = folder.absolutePath.removePrefix(Storage.root.absolutePath).trim('/')
        if (isAppFolder(path) && path.split('/').size > 3) folder.delete()
    }

    // endregion
}
