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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputLayout
import java.util.concurrent.Executors
import kotlin.concurrent.thread

import com.google.android.material.appbar.MaterialToolbar
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.color.MaterialColors

private val THEMES = arrayOf("Dark", "Light", "Follow the phone")

class SettingsActivity : AppCompatActivity() {
    private lateinit var bubbleSwitch: MaterialSwitch
    private lateinit var copySwitch: MaterialSwitch
    private lateinit var accounts: View
    private lateinit var engine: View
    private var installed: String? = null
    private var releases: List<String> = emptyList()
    private var installing = false

    private val saveBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri ?: return@registerForActivityResult
        val result = runCatching { contentResolver.openOutputStream(uri)!!.use { it.write(Backup.export(this).toByteArray()) } }
        toast(if (result.isSuccess) "Backup saved" else "Could not save: ${result.exceptionOrNull()?.message}")
    }

    private val openBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@registerForActivityResult
        MaterialAlertDialogBuilder(this)
            .setTitle("Restore this backup?")
            .setMessage("Your favourites, playlists, history and settings will be replaced by the ones in the file.")
            .setPositiveButton("Restore") { _, _ ->
                val result = runCatching {
                    Backup.import(this, contentResolver.openInputStream(uri)!!.use { it.readLimited() })
                }
                result.onSuccess {
                    toast("Restored")
                    App.setTheme(this, App.theme(this))
                    recreate()
                }.onFailure { toast("Could not restore: ${it.message}") }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }
        val tools = findViewById<LinearLayout>(R.id.tools)
        bubbleSwitch = row(tools, R.drawable.ic_download, "Floating button", "Copy a link in any app, then tap it") {
            toggleBubble()
        }.findViewById(R.id.toggle)
        bubbleSwitch.visibility = View.VISIBLE
        copySwitch = row(tools, R.drawable.ic_paste, "Button after Copy link", "Optional. Appears only when you copy a link") {
            copyLinkSettings()
        }.findViewById(R.id.toggle)
        copySwitch.visibility = View.VISIBLE
        val prefs = getSharedPreferences("prism", MODE_PRIVATE)
        val background = row(tools, R.drawable.ic_music, "Background play", "Keep playing when you leave the player") {}
        val backgroundSwitch = background.findViewById<MaterialSwitch>(R.id.toggle)
        backgroundSwitch.visibility = View.VISIBLE
        backgroundSwitch.isChecked = prefs.getBoolean("background", true)
        background.setOnClickListener {
            backgroundSwitch.isChecked = !backgroundSwitch.isChecked
            prefs.edit().putBoolean("background", backgroundSwitch.isChecked).apply()
        }
        row(tools, R.drawable.ic_image, "Theme", THEMES[App.theme(this)]) { chooseTheme() }
        accounts = row(tools, R.drawable.ic_person, "Accounts", "") { chooseSite() }
        engine = row(tools, R.drawable.ic_refresh, "Download engine", "Checking version…") { if (ENGINE_UPDATES) chooseVersion() }
        if (ENGINE_UPDATES) engine.findViewById<View>(R.id.action).apply {
            visibility = View.VISIBLE
            setOnClickListener { releases.firstOrNull()?.let(::install) }
        }
        checkEngine()
        downloadSettings(tools)
        section(tools, "Backup")
        row(tools, R.drawable.ic_download, "Back up", "Favourites, playlists, history and settings to a file") {
            saveBackup.launch("StreamQube backup.json")
        }
        row(tools, R.drawable.ic_refresh, "Restore", "From a StreamQube backup file") {
            openBackup.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        about(tools)
    }

    private var aboutEngine: TextView? = null
    private val aboutLines = mutableListOf<Pair<String, () -> String>>()

    /** What the app is and where it runs: for bug reports, and the licence notices the app owes. */
    private fun about(tools: LinearLayout) {
        section(tools, "About")
        val unit = resources.displayMetrics.density
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, (4 * unit).toInt(), 0, (4 * unit).toInt()) }
        tools.addView(com.google.android.material.card.MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { setMargins((12 * unit).toInt(), (8 * unit).toInt(), (12 * unit).toInt(), (8 * unit).toInt()) }
            addView(rows)
        })
        val info = packageManager.getPackageInfo(packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
        val date = DateUtils.formatDateTime(this, info.lastUpdateTime, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR)
        fun line(icon: Int, title: String, value: () -> String, action: () -> Unit = {}): TextView {
            aboutLines += title to value
            return row(rows, icon, title, value()) { action() }.findViewById(R.id.subtitle)
        }
        line(R.drawable.ic_play, "StreamQube", { "Version ${info.versionName} (build ${info.longVersionCode})" })
        line(R.drawable.ic_download, "Edition", { FLAVOR_NAME })
        line(R.drawable.ic_folder, "Package", { packageName })
        line(R.drawable.ic_refresh, "Installed or updated", { date })
        line(R.drawable.ic_settings, "Android", { "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})" })
        line(R.drawable.ic_tv, "Device", { "${Build.MANUFACTURER} ${Build.MODEL} · ${applicationInfo.nativeLibraryDir.substringAfterLast('/')}" })
        aboutEngine = line(R.drawable.ic_stream, "Download engine", { installed?.let { "yt-dlp $it" } ?: "Not installed yet" })
        line(R.drawable.ic_lock, "Signed with", { signer(info) })
        line(R.drawable.ic_chat, "Licence", { "GPL-3.0-or-later" })
        line(R.drawable.ic_web, "Source code", { getString(R.string.source_url) }) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.source_url)))) }
        }
        row(rows, R.drawable.ic_web, "Keep Android open", "Why sideloading matters and how to speak up") {
            KeepAndroidOpen.show(this, fromSettings = true)
        }
        val power = getSystemService(android.os.PowerManager::class.java)
        row(rows, R.drawable.ic_download, "Background downloads",
            if (power.isIgnoringBatteryOptimizations(packageName)) "Battery saving leaves StreamQube alone"
            else "If long downloads stop, let StreamQube run in the background in battery settings") {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
        val buttons = LinearLayout(this).apply { setPadding((12 * unit).toInt(), 0, (12 * unit).toInt(), (24 * unit).toInt()) }
        fun button(label: String, action: () -> Unit) = buttons.addView(
            com.google.android.material.button.MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = label
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (8 * unit).toInt() }
        )
        button("Copy details") {
            val text = aboutLines.joinToString("\n") { (title, value) -> "$title: ${value()}" }
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("StreamQube details", text))
            toast("Details copied")
        }
        button("Open-source licences") { showNotices() }
        tools.addView(buttons)
    }

    /** "Debug key" for builds signed on a developer's computer; otherwise the start of the certificate's fingerprint. */
    private fun signer(info: android.content.pm.PackageInfo): String = runCatching {
        val bytes = info.signingInfo!!.apkContentsSigners.first().toByteArray()
        val cert = java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(bytes.inputStream()) as java.security.cert.X509Certificate
        if ("CN=Android Debug" in cert.subjectX500Principal.name) "Debug key"
        else "Release key · " + java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.take(16)
    }.getOrDefault("Unknown")

    private fun showNotices() {
        val text = runCatching { assets.open("THIRD_PARTY.md").bufferedReader().use { it.readText() } }.getOrDefault("The notices could not be read.")
        val pad = (24 * resources.displayMetrics.density).toInt()
        MaterialAlertDialogBuilder(this)
            .setTitle("Open-source licences")
            .setView(ScrollView(this).apply {
                addView(TextView(this@SettingsActivity).apply { this.text = text; setTextIsSelectable(true); setPadding(pad, pad / 2, pad, pad) })
            })
            .setPositiveButton("Close", null)
            .show()
    }

    /** Header above a group of rows. */
    private fun section(parent: LinearLayout, title: String) {
        parent.addView(TextView(this).apply {
            text = title
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
            setPadding((16 * resources.displayMetrics.density).toInt(), (20 * resources.displayMetrics.density).toInt(), 0, 0)
        })
    }

    /** A row with a switch remembered under [key]. */
    private fun switchRow(parent: LinearLayout, icon: Int, title: String, subtitle: String, key: String, default: Boolean) {
        val view = row(parent, icon, title, subtitle) {}
        val toggle = view.findViewById<MaterialSwitch>(R.id.toggle)
        toggle.visibility = View.VISIBLE
        toggle.isChecked = Options.getBoolean(this, key, default)
        view.setOnClickListener {
            toggle.isChecked = !toggle.isChecked
            Options.set(this, key, toggle.isChecked)
        }
    }

    private fun downloadSettings(tools: LinearLayout) {
        section(tools, "Downloads")
        val parallel = row(tools, R.drawable.ic_download, "Downloads at once", "${Options.parallel(this)}") {}
        parallel.setOnClickListener {
            val choices = arrayOf("1", "2", "3", "4")
            MaterialAlertDialogBuilder(this)
                .setTitle("Downloads at once")
                .setSingleChoiceItems(choices, Options.parallel(this) - 1) { dialog, i ->
                    Options.set(this, "parallel", i + 1)
                    parallel.findViewById<TextView>(R.id.subtitle).text = "${i + 1}"
                    dialog.dismiss()
                    if (DownloadService.jobs.isNotEmpty()) toast("Applies once the current queue is finished")
                }
                .show()
        }
        val audio = row(tools, R.drawable.ic_music, "Audio format", Options.audioFormat(this).uppercase()) {}
        audio.setOnClickListener {
            val formats = Options.AUDIO_FORMATS
            MaterialAlertDialogBuilder(this)
                .setTitle("Audio format")
                .setSingleChoiceItems(
                    arrayOf("MP3 (plays everywhere)", "M4A (smaller, same quality)", "Opus (smallest)"),
                    formats.indexOf(Options.audioFormat(this))
                ) { dialog, i ->
                    Options.set(this, "audioFormat", formats[i])
                    audio.findViewById<TextView>(R.id.subtitle).text = formats[i].uppercase()
                    dialog.dismiss()
                }
                .show()
        }
        switchRow(tools, R.drawable.ic_folder, "Whole playlists", "A playlist link saves every video in it", "playlists", false)
        switchRow(tools, R.drawable.ic_chat, "Subtitles", "Add English and phone-language subtitles to videos", "subtitles", false)
        switchRow(tools, R.drawable.ic_play, "Skip sponsors", "Cut sponsor segments out of YouTube videos (SponsorBlock)", "sponsorblock", false)
        switchRow(tools, R.drawable.ic_refresh, "Resume downloads after restart", "Unfinished downloads continue when StreamQube or the phone starts again", "resume", true)
        switchRow(tools, R.drawable.ic_person, "Profile downloads: pause between requests", "Waits a little between posts, so sites are less likely to block a long run", "profileSleep", true)
        switchRow(tools, R.drawable.ic_stream, "Wi-Fi only", "Downloads wait while on mobile data", "wifiOnly", false)
        if (ENGINE_UPDATES) {
            val view = row(tools, R.drawable.ic_refresh, "Update the download engine automatically",
                "Fetches new yt-dlp releases from GitHub every few days, checked against their published checksums. Because of this, F-Droid marks the app with the Non-Free Network Services anti-feature.") {}
            val toggle = view.findViewById<MaterialSwitch>(R.id.toggle)
            toggle.visibility = View.VISIBLE
            toggle.isChecked = Options.autoUpdate(this)
            view.setOnClickListener {
                if (toggle.isChecked) {
                    toggle.isChecked = false
                    Options.set(this, "autoUpdate", false)
                } else consentToDownloads {
                    toggle.isChecked = true
                    Options.set(this, "autoUpdate", true)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        bubbleSwitch.isChecked = BubbleService.running
        copySwitch.isChecked = CopyLinkService.isEnabled(this)
        showAccounts()
    }

    private fun chooseTheme() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Theme")
            .setSingleChoiceItems(THEMES, App.theme(this)) { dialog, i ->
                dialog.dismiss()
                App.setTheme(this, i)
                recreate()
            }
            .show()
    }

    private fun row(parent: LinearLayout, icon: Int, title: String, subtitle: String, action: () -> Unit): View {
        val view = layoutInflater.inflate(R.layout.row, parent, false)
        view.findViewById<ImageView>(R.id.icon).setImageDrawable(ContextCompat.getDrawable(this, icon))
        view.findViewById<TextView>(R.id.title).text = title
        view.findViewById<TextView>(R.id.subtitle).text = subtitle
        view.setOnClickListener { action() }
        parent.addView(view)
        return view
    }

    private fun toggleBubble() {
        val intent = Intent(this, BubbleService::class.java)
        when {
            BubbleService.running -> {
                stopService(intent)
                bubbleSwitch.isChecked = false
            }
            Settings.canDrawOverlays(this) -> {
                startForegroundService(intent)
                bubbleSwitch.isChecked = true
            }
            else -> startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
    }

    /** Android only lets the user switch an accessibility service on or off, in system settings. */
    private fun copyLinkSettings() {
        val names = CopyLinkService.APPS.keys.toTypedArray()
        val chosen = CopyLinkService.watchedApps(this).toMutableSet()
        val enabled = CopyLinkService.isEnabled(this)
        MaterialAlertDialogBuilder(this)
            .setTitle("Watch Copy link in")
            .setMultiChoiceItems(names, BooleanArray(names.size) { names[it] in chosen }) { _, i, checked ->
                if (checked) chosen.add(names[i]) else chosen.remove(names[i])
                CopyLinkService.setWatchedApps(this, chosen.toSet())
            }
            .setPositiveButton(if (enabled) "Turn off in settings" else "Turn on") { _, _ ->
                if (enabled) openAccessibilitySettings() else explainAccess()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun explainAccess() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Needs Accessibility access")
            .setMessage(
                getString(R.string.copy_link_description) +
                    "\n\nIn the next screen open Installed apps, then StreamQube. If Android says the setting is restricted, " +
                    "open StreamQube's App info, tap the menu and choose Allow restricted settings. " +
                    "Some banking apps refuse to run while an accessibility service is on."
            )
            .setPositiveButton("Open settings") { _, _ -> openAccessibilitySettings() }
            .setNeutralButton("App info") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openAccessibilitySettings() = startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

    private fun showAccounts() {
        val connected = LoginActivity.connected(this)
        val subtitle = accounts.findViewById<TextView>(R.id.subtitle)
        subtitle.text = if (connected.isEmpty()) "Sign in for stories and private posts" else connected.joinToString(" · ")
        val dot = accounts.findViewById<View>(R.id.dot)
        dot.visibility = if (connected.isEmpty()) View.GONE else View.VISIBLE
        // so the status is not conveyed by colour alone to screen readers
        dot.contentDescription = "Signed in"
    }

    /** Tapping a site opens it; signed-in sites also get a dot and a logout button. */
    private fun chooseSite() {
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Accounts")
            .setView(ScrollView(this).apply { addView(list) })
            .setNegativeButton("Close", null)
            .setNeutralButton("Sign out of all", null)
            .create()
        fun fill() {
            list.removeAllViews()
            val connected = LoginActivity.connected(this)
            LoginActivity.SITES.keys.forEach { site ->
                val item = row(list, R.drawable.ic_person, site, "") {
                    dialog.dismiss()
                    if (site !in connected) toast("Automated downloading can get an account restricted")
                    startActivity(Intent(this, LoginActivity::class.java).putExtra("site", site))
                }
                item.findViewById<View>(R.id.subtitle).visibility = View.GONE
                item.minimumHeight = (56 * resources.displayMetrics.density).toInt()
                item.setPadding(item.paddingLeft * 3 / 2, 0, item.paddingRight / 2, 0)
                if (site !in connected) return@forEach
                item.findViewById<View>(R.id.dot).apply {
                    visibility = View.VISIBLE
                    contentDescription = "Signed in"
                }
                item.findViewById<ImageButton>(R.id.more).apply {
                    visibility = View.VISIBLE
                    setImageResource(R.drawable.ic_logout)
                    contentDescription = "Sign out of $site"
                    setOnClickListener {
                        LoginActivity.signOut(this@SettingsActivity, site)
                        showAccounts()
                        fill()
                        toast("Signed out of $site")
                    }
                }
            }
        }
        fill()
        dialog.show()
        // set after show() so that signing out keeps the list open
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            LoginActivity.signOut(this)
            showAccounts()
            fill()
        }
    }

    private fun checkEngine() {
        showEngine()
        thread {
            val current = runCatching { Engine.current(this) }.getOrNull()
            runOnUiThread {
                installed = current
                showEngine()
            }
            if (!ENGINE_UPDATES) return@thread
            val found = runCatching { Engine.releases() }.getOrDefault(emptyList())
            runOnUiThread {
                releases = found
                showEngine()
            }
        }
    }

    /** The Update button is enabled only when GitHub has something newer than what is installed. */
    private fun showEngine() {
        aboutEngine?.text = installed?.let { "yt-dlp $it" } ?: "Not installed yet"
        val current = installed
        val latest = releases.firstOrNull()
        val newer = current != null && latest != null && compareVersions(latest, current) > 0
        engine.findViewById<TextView>(R.id.subtitle).text = when {
            installing -> "Installing…"
            current == null -> "Checking version…"
            !ENGINE_UPDATES -> "Built-in yt-dlp · updated with the app"
            latest == null -> "yt-dlp $current"
            newer -> "yt-dlp $current · $latest available"
            else -> "yt-dlp $current · up to date"
        }
        engine.findViewById<View>(R.id.action).isEnabled = newer && !installing
    }

    private var consented = false

    /** Downloading code from outside the app store is asked first, where the store requires it; saying no is as easy as yes. */
    private fun consentToDownloads(then: () -> Unit) {
        if (ENGINE_UPDATES_BY_DEFAULT || consented) return then()
        MaterialAlertDialogBuilder(this)
            .setTitle("Download engine updates from GitHub?")
            .setMessage(
                "StreamQube would fetch new versions of yt-dlp, the program that does the downloading, from yt-dlp's GitHub page and run them. " +
                    "They are checked against yt-dlp's published checksums, but they are not reviewed by F-Droid or the store you installed StreamQube from. " +
                    "Without updates, the built-in version is used, which changes only with app updates."
            )
            .setPositiveButton("Allow") { _, _ ->
                consented = true
                then()
            }
            .setNegativeButton("Don't allow", null)
            .show()
    }

    private fun chooseVersion() {
        if (releases.isEmpty()) {
            toast("Could not load versions. Checking again…")
            return checkEngine()
        }
        val labels = releases.mapIndexed { i, version ->
            version + (if (i == 0) "  (latest)" else "") + (if (version == installed) "  ✓ installed" else "")
        }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Install a version")
            .setItems(labels) { _, i -> if (releases[i] != installed) install(releases[i]) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun install(version: String) = consentToDownloads { installNow(version) }

    private fun installNow(version: String) {
        if (installing) return
        if (DownloadService.busy) return toast("Wait for the current downloads to finish")
        installing = true
        showEngine()
        thread {
            val result = runCatching { Engine.install(applicationContext, version) }
            runOnUiThread {
                installing = false
                result.onSuccess { installed = version }
                showEngine()
                toast(result.fold({ "Installed yt-dlp $version" }, { "Install failed: ${it.message}" }))
            }
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}
