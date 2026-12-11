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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == Intent.ACTION_SEND) ask(firstUrl(intent.getStringExtra(Intent.EXTRA_TEXT)))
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
        sheet.setOnDismissListener { finish() }
        sheet.behavior.skipCollapsed = true
        sheet.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        sheet.show()
    }
}
