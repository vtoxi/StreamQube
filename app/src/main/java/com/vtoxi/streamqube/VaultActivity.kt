package com.vtoxi.streamqube

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.concurrent.Executors

/** The locked list of hidden files. Asks for the PIN (or fingerprint) every time it is opened. */
class VaultActivity : AppCompatActivity() {
    private var firstPin: String? = null
    private var items: List<Hidden> = emptyList()
    private val loader = Executors.newFixedThreadPool(2)
    private val adapter = Adapter()
    private var unlocked = false
    private val selected = LinkedHashSet<String>()
    private var grid = false
    private lateinit var list: RecyclerView
    private lateinit var viewToggle: MenuItem

    private val leaveSelection = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = clearSelection()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // no screenshots, and a blank preview in the recent apps list
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_vault)
        findViewById<MaterialToolbar>(R.id.toolbar).apply {
            setNavigationOnClickListener { if (selected.isEmpty()) finish() else clearSelection() }
            viewToggle = menu.add("Grid view").setOnMenuItemClickListener {
                grid = !grid
                getSharedPreferences("prism", MODE_PRIVATE).edit().putBoolean("vaultGrid", grid).apply()
                adapter.notifyDataSetChanged()
                showBars()
                true
            }
            viewToggle.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            menu.add(2, 0, 0, "Select all").setOnMenuItemClickListener {
                selected.addAll(items.map { it.id })
                adapter.notifyDataSetChanged()
                showBars()
                true
            }.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            menu.add(1, 0, 0, "Change PIN").setOnMenuItemClickListener { changePin(); true }
            menu.add(1, 0, 0, "Fingerprint unlock").setCheckable(true).setChecked(Vault.useFingerprint(this@VaultActivity))
                .setOnMenuItemClickListener {
                    it.isChecked = !it.isChecked
                    Vault.setUseFingerprint(this@VaultActivity, it.isChecked)
                    true
                }
        }
        list = findViewById(R.id.vaultList)
        list.layoutManager = gridManager(list) { !grid }
        list.adapter = adapter
        onBackPressedDispatcher.addCallback(this, leaveSelection)
        val pin = findViewById<EditText>(R.id.pin)
        findViewById<View>(R.id.unlock).setOnClickListener { submit(pin.text.toString()) }
        pin.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) submit(pin.text.toString())
            action == EditorInfo.IME_ACTION_DONE
        }
        findViewById<View>(R.id.useFingerprint).setOnClickListener { askFingerprint() }
        findViewById<View>(R.id.addFiles).setOnClickListener {
            startActivity(Intent(this, FilesActivity::class.java))
            toast("Long-press files to select them, then choose Move to vault")
        }
        showLock()
    }

    override fun onResume() {
        super.onResume()
        if (unlocked) reload()
        if (!Storage.hasAccess(this)) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Allow access to all files")
                .setMessage("The vault keeps files in a hidden folder on your phone storage, which needs this permission.")
                .setPositiveButton("Allow") { _, _ -> Storage.requestAccess(this) }
                .setNegativeButton("Close") { _, _ -> finish() }
                .show()
        }
    }

    override fun onStop() {
        super.onStop()
        // locks again whenever it is left, unless it was only to play one of its files
        if (!isChangingConfigurations && !playing) {
            unlocked = false
            showLock()
        }
        playing = false
    }

    override fun onDestroy() {
        super.onDestroy()
        loader.shutdown()
    }

    private var playing = false

    private fun showLock() {
        clearSelection()
        findViewById<View>(R.id.lock).visibility = View.VISIBLE
        findViewById<View>(R.id.content).visibility = View.GONE
        findViewById<EditText>(R.id.pin).text.clear()
        val setting = !Vault.hasPin(this)
        findViewById<TextView>(R.id.lockTitle).text = when {
            setting && firstPin == null -> "Choose a PIN"
            setting -> "Enter it again"
            else -> "Enter your PIN"
        }
        findViewById<TextView>(R.id.lockHint).text =
            if (setting) "4 to 8 digits. There is no way to recover it, so pick one you will remember." else ""
        val canFingerprint = !setting && Vault.useFingerprint(this) &&
            BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
        findViewById<View>(R.id.useFingerprint).visibility = if (canFingerprint) View.VISIBLE else View.GONE
        if (canFingerprint) askFingerprint()
    }

    private fun submit(pin: String) {
        if (pin.length !in 4..8) return toast("Use 4 to 8 digits")
        if (!Vault.hasPin(this)) {
            val first = firstPin
            when {
                first == null -> firstPin = pin
                first == pin -> {
                    Vault.setPin(this, pin)
                    firstPin = null
                    return open()
                }
                else -> {
                    firstPin = null
                    toast("The PINs did not match. Try again.")
                }
            }
            return showLock()
        }
        if (Vault.checkPin(this, pin)) open() else {
            findViewById<EditText>(R.id.pin).text.clear()
            toast("Wrong PIN")
        }
    }

    private fun askFingerprint() {
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = open()
        })
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("Unlock vault")
                .setNegativeButtonText("Use PIN")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                .build()
        )
    }

    private fun open() {
        unlocked = true
        showBars()
        findViewById<View>(R.id.lock).visibility = View.GONE
        findViewById<View>(R.id.content).visibility = View.VISIBLE
        // the PIN box has just been hidden, so nothing has focus any more; its window still owns the keyboard
        getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            .hideSoftInputFromWindow(window.decorView.windowToken, 0)
        reload()
    }

    private fun changePin() {
        if (!unlocked) return toast("Unlock first")
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "New PIN, 4 to 8 digits"
        }
        val margin = (24 * resources.displayMetrics.density).toInt()
        MaterialAlertDialogBuilder(this)
            .setTitle("Change PIN")
            .setView(FrameLayout(this).apply { setPadding(margin, 0, margin, 0); addView(input) })
            .setPositiveButton("Save") { _, _ ->
                val pin = input.text.toString()
                if (pin.length !in 4..8 || !pin.all(Char::isDigit)) toast("Use 4 to 8 digits")
                else {
                    Vault.setPin(this, pin)
                    toast("PIN changed")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun reload() {
        if (loader.isShutdown) return
        loader.execute {
            val list = Vault.list().sortedByDescending { it.hiddenAt }
            val prefs = getSharedPreferences("prism", MODE_PRIVATE)
            val asGrid = if (prefs.contains("vaultGrid")) prefs.getBoolean("vaultGrid", false) else mostlyPictures(list.map { it.kind })
            runOnUiThread {
                items = list
                grid = asGrid
                selected.retainAll(list.map { it.id }.toSet())
                showBars()
                adapter.notifyDataSetChanged()
                findViewById<View>(R.id.vaultEmpty).visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                findViewById<TextView>(R.id.vaultInfo).text =
                    "${list.size} hidden · ${Formatter.formatShortFileSize(this, list.sumOf { it.size })}. " +
                        "Hidden from the gallery and other apps, but not encrypted."
            }
        }
    }

    private fun toggle(item: Hidden) {
        if (!selected.remove(item.id)) selected.add(item.id)
        adapter.notifyDataSetChanged()
        showBars()
    }

    private fun clearSelection() {
        selected.clear()
        adapter.notifyDataSetChanged()
        showBars()
    }

    /** The top bar and the bar of actions, for the selection as it is now. */
    private fun showBars() {
        val selecting = selected.isNotEmpty()
        leaveSelection.isEnabled = selecting
        findViewById<MaterialToolbar>(R.id.toolbar).apply {
            title = if (selecting) "${selected.size} selected" else "Vault"
            setNavigationIcon(if (selecting) R.drawable.ic_close else R.drawable.ic_back)
            navigationContentDescription = if (selecting) "Cancel selection" else "Back"
            menu.setGroupVisible(1, !selecting)
            menu.setGroupVisible(2, selecting)
        }
        viewToggle.isVisible = unlocked && !selecting && items.isNotEmpty()
        viewToggle.setIcon(if (grid) R.drawable.ic_list else R.drawable.ic_tools)
        viewToggle.title = if (grid) "List view" else "Grid view"
        findViewById<View>(R.id.addFiles).visibility = if (selecting) View.GONE else View.VISIBLE
        val bar = findViewById<LinearLayout>(R.id.selectBar)
        bar.visibility = if (selecting) View.VISIBLE else View.GONE
        if (!selecting) return
        val chosen = items.filter { it.id in selected }
        val actions = mutableListOf(
            BarAction("Restore", R.drawable.ic_folder) {
                clearSelection()
                work("Restored") { Vault.restore(this, chosen) }
            },
            BarAction("Delete", R.drawable.ic_delete) { confirmDelete(chosen) },
        )
        if (chosen.size == 1) actions.add(1, BarAction("Rename", R.drawable.ic_paste) { rename(chosen[0]) })
        fillSelectBar(bar, actions)
    }

    private fun confirmDelete(chosen: List<Hidden>) {
        MaterialAlertDialogBuilder(this)
            .setTitle(if (chosen.size == 1) "Delete ${chosen[0].name}?" else "Delete ${chosen.size} files?")
            .setMessage("${if (chosen.size == 1) "It" else "They"} will be permanently deleted from this phone.")
            .setPositiveButton("Delete") { _, _ ->
                clearSelection()
                work("Deleted") { Vault.delete(chosen) }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun play(item: Hidden) {
        val media = items.filter { it.kind == Kind.VIDEO || it.kind == Kind.AUDIO }
        if (item.kind != Kind.VIDEO && item.kind != Kind.AUDIO) {
            return toast("Restore this file to open it in another app")
        }
        playing = true
        PlayQueue.play(this, media.map { Uri.fromFile(Vault.fileOf(it)) to it.name }, media.indexOf(item), private = true)
    }

    private fun menu(anchor: View, item: Hidden) {
        PopupMenu(this, anchor).apply {
            val restore = menu.add("Restore to ${item.from.removePrefix(Storage.root.absolutePath).ifEmpty { "/" }}")
            val rename = menu.add("Rename")
            val delete = menu.add("Delete for good")
            setOnMenuItemClickListener {
                when (it) {
                    restore -> work("Restored") { Vault.restore(this@VaultActivity, listOf(item)) }
                    rename -> rename(item)
                    delete -> confirmDelete(listOf(item))
                }
                true
            }
            show()
        }
    }

    private fun rename(item: Hidden) {
        val input = EditText(this).apply { setText(item.name.substringBeforeLast('.')) }
        val margin = (24 * resources.displayMetrics.density).toInt()
        MaterialAlertDialogBuilder(this)
            .setTitle("Rename")
            .setView(FrameLayout(this).apply { setPadding(margin, 0, margin, 0); addView(input) })
            .setPositiveButton("Rename") { _, _ ->
                renamed(item.name, input.text.toString())?.let { name -> work(null) { Vault.rename(item, name); 1 } }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun work(done: String?, action: () -> Int) {
        loader.execute {
            val result = runCatching(action)
            runOnUiThread {
                result.onFailure { toast("Failed: ${it.message}") }
                    .onSuccess { if (done != null) toast("$done $it") }
                reload()
            }
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private class Holder(view: View) : RecyclerView.ViewHolder(view)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = items.size

        override fun getItemViewType(position: Int) = if (grid) R.layout.tile else R.layout.row

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(layoutInflater.inflate(viewType, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val view = holder.itemView
            view.findViewById<TextView>(R.id.title).text = item.name
            view.findViewById<TextView?>(R.id.subtitle)?.text = listOf(
                Formatter.formatShortFileSize(this@VaultActivity, item.size),
                "hidden " + DateUtils.getRelativeTimeSpanString(item.hiddenAt)
            ).joinToString(" · ")
            view.setOnClickListener { if (selected.isEmpty()) play(item) else toggle(item) }
            view.findViewById<View?>(R.id.more)?.apply {
                visibility = if (selected.isEmpty()) View.VISIBLE else View.GONE
                setOnClickListener { menu(it, item) }
            }
            view.setOnLongClickListener { toggle(item); true }
            bindThumbnail(view.findViewById(R.id.icon), Vault.fileOf(item), item.kind, loader, if (grid) tileSide(list) else 0)
            showPicked(view, item.id in selected, grid, item.kind)
        }
    }
}

/** Square thumbnail with the type icon until (or unless) a picture is found. */
fun bindThumbnail(icon: ImageView, file: java.io.File, kind: Kind, loader: java.util.concurrent.ExecutorService, tile: Int = 0) {
    val side = if (tile > 0) tile else (44 * icon.resources.displayMetrics.density).toInt()
    icon.layoutParams = icon.layoutParams.apply { width = side; height = side }
    icon.setBackgroundResource(if (tile > 0) R.drawable.thumb_large else R.drawable.thumb)
    icon.clipToOutline = true
    icon.tag = file.absolutePath
    // the type icon fills a third of a tile
    val inset = tile / 3
    icon.setPadding(inset, inset, inset, inset)
    icon.scaleType = if (tile > 0) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER
    icon.setImageResource(kindIcon(kind))
    if (kind != Kind.VIDEO && kind != Kind.IMAGE && kind != Kind.AUDIO) return
    Storage.cachedThumbnail(file, side)?.let {
        icon.setPadding(0, 0, 0, 0)
        icon.scaleType = ImageView.ScaleType.CENTER_CROP
        icon.setImageBitmap(it)
        return
    }
    if (loader.isShutdown) return
    loader.execute {
        val bitmap = Storage.thumbnail(file, side, kind) ?: return@execute
        icon.post {
            if (icon.tag == file.absolutePath) {
                icon.setPadding(0, 0, 0, 0)
                icon.scaleType = ImageView.ScaleType.CENTER_CROP
                icon.setImageBitmap(bitmap)
            }
        }
    }
}
