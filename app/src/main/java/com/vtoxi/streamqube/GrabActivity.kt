package com.vtoxi.streamqube

import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.bottomsheet.BottomSheetDialog

/** Opened by the Share menu or the bubble: asks video or audio, then queues the download. */
class GrabActivity : AppCompatActivity() {
    private var asked = false
    private var profileChosen = false

    /** Every post of a profile: a quick look at the profile first, then what to keep. */
    private fun askProfile(url: String) {
        val unit = resources.displayMetrics.density
        fun px(v: Int) = (v * unit).toInt()
        val platform = platformOf(url)
        var name = profileSlug(url)
        val root = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(px(24), px(24), px(24), px(24)) }
        root.addView(TextView(this).apply { text = "Download whole profile"; setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall) })
        val summary = TextView(this).apply { text = "$platform · $name · checking…"; setPadding(0, px(4), 0, px(16)) }
        root.addView(summary)
        fun group(labels: List<String>, checked: Int): com.google.android.material.chip.ChipGroup =
            com.google.android.material.chip.ChipGroup(this).apply {
                isSingleSelection = true
                isSelectionRequired = true
                labels.forEachIndexed { i, label ->
                    addView(com.google.android.material.chip.Chip(this@GrabActivity, null, com.google.android.material.R.attr.chipStyle).apply {
                        id = 100 + i
                        text = label
                        isCheckable = true
                        isChecked = i == checked
                    })
                }
            }
        val kinds = group(listOf("Videos and images", "Videos only", "Images only"), 0)
        val newest = group(listOf("All posts", "Newest 25", "Newest 100"), 0)
        root.addView(kinds)
        root.addView(newest)
        val skip = com.google.android.material.materialswitch.MaterialSwitch(this).apply { text = "Skip already downloaded"; isChecked = true }
        root.addView(skip)
        root.addView(TextView(this).apply {
            text = "Instagram, Facebook, X and LinkedIn usually need you signed in under Settings > Accounts. Private accounts stay private."
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            setPadding(0, px(8), 0, px(8))
        })
        val sheet = BottomSheetDialog(this)
        fun button(label: String, outlined: Boolean, action: () -> Unit) = root.addView(
            com.google.android.material.button.MaterialButton(this, null, if (outlined) com.google.android.material.R.attr.materialButtonOutlinedStyle else com.google.android.material.R.attr.materialButtonStyle).apply {
                text = label
                setOnClickListener { action() }
            }, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, px(56)).apply { topMargin = px(8) }
        )
        button("Download", false) {
            val options = ProfileOptions(name, kinds.checkedChipId - 100, listOf(0, 25, 100)[newest.checkedChipId - 100], skip.isChecked)
            DownloadService.start(this, url, false, savedQuality(this), options)
            Toast.makeText(this, "Downloading $platform · $name", Toast.LENGTH_SHORT).show()
            sheet.dismiss()
        }
        button("Follow this profile", true) {
            FollowingActivity.follow(this, url, "$platform · $name")
            sheet.dismiss()
        }
        sheet.setContentView(android.widget.ScrollView(this).apply { addView(root) })
        sheet.setOnDismissListener { finish() }
        sheet.behavior.skipCollapsed = true
        sheet.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        sheet.show()
        val app = applicationContext
        kotlin.concurrent.thread {
            val found = runCatching { probeProfile(app, url) }.getOrNull()
            runOnUiThread {
                if (found != null) {
                    if (found.first.isNotBlank()) name = safeName(found.first)
                    summary.text = "$platform · $name" + (found.second?.let { " · about $it posts" } ?: "")
                } else summary.text = "$platform · $name"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val files = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> emptyList()
        }
        if (files.isNotEmpty()) saveShared(files)
        else if (intent.action == Intent.ACTION_SEND) ask(firstUrl(intent.getStringExtra(Intent.EXTRA_TEXT)))
    }

    /** Videos and photos shared from WhatsApp, Gallery and others are kept like downloads. */
    private fun saveShared(files: List<android.net.Uri>) {
        asked = true
        val app = applicationContext
        kotlin.concurrent.thread {
            val saved = files.count { uri ->
                runCatching {
                    val name = app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: uri.lastPathSegment ?: "shared"
                    val folder = if (app.contentResolver.getType(uri)?.startsWith("image") == true) "Photos" else "Videos"
                    app.contentResolver.openInputStream(uri)!!.use { saveToDownloads(app, name, it, folder) }
                }.onFailure { android.util.Log.w("GrabActivity", "save shared $uri", it) }.isSuccess
            }
            runOnUiThread {
                Toast.makeText(app, if (saved > 0) "Saved $saved to Download/StreamQube" else "Could not save that file", Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !asked) {
            val clip = getSystemService(ClipboardManager::class.java).primaryClip
            ask(firstUrl(clip?.getItemAt(0)?.coerceToText(this)))
        }
    }

    private fun ask(url: String?) {
        asked = true
        if (url == null) {
            Toast.makeText(this, "No link found. Copy a link first.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val sheet = BottomSheetDialog(this)
        sheet.setContentView(R.layout.sheet)
        sheet.findViewById<TextView>(R.id.url)!!.text = url
        bindQuality(sheet.findViewById(R.id.quality)!!)
        sheet.findViewById<TextView>(R.id.audio)!!.text = "Audio only (${Options.audioFormat(this).uppercase()})"
        fun go(audio: Boolean) {
            DownloadService.start(this, url, audio, savedQuality(this))
            Toast.makeText(this, "Download queued", Toast.LENGTH_SHORT).show()
            sheet.dismiss()
        }
        sheet.findViewById<View>(R.id.video)!!.setOnClickListener { go(false) }
        sheet.findViewById<View>(R.id.audio)!!.setOnClickListener { go(true) }
        sheet.findViewById<TextView>(R.id.play)!!.apply {
            visibility = View.VISIBLE
            text = if (looksPlayable(url)) "Play stream" else "Watch now without saving"
            setOnClickListener {
                if (looksPlayable(url)) {
                    PlayQueue.audio = emptyMap()
                    PlayQueue.play(this@GrabActivity, listOf(android.net.Uri.parse(url) to url.substringAfter("://")), 0)
                } else Streamer.watch(this@GrabActivity, url)
                sheet.dismiss()
            }
        }
        if (isProfileUrl(url)) sheet.findViewById<android.widget.LinearLayout>(R.id.sheetRoot)?.addView(
            com.google.android.material.button.MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Download whole profile"
                setOnClickListener {
                    profileChosen = true
                    sheet.dismiss()
                    askProfile(url)
                }
            }, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, (56 * resources.displayMetrics.density).toInt())
                .apply { topMargin = (8 * resources.displayMetrics.density).toInt() }
        )
        sheet.setOnDismissListener { if (!profileChosen) finish() }
        sheet.behavior.skipCollapsed = true
        sheet.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        sheet.show()
    }
}
