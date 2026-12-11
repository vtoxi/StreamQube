package com.vtoxi.streamqube

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup

/** A link box to play or download, then continue watching, favourites and recently played. */
class HomeFragment : Screen(R.layout.fragment_home) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val input = findViewById<EditText>(R.id.stream)
        fun open() {
            val url = input.text.toString().trim()
            if (!isStreamUrl(url)) return toast("Enter a full address, such as rtsp:// or https://")
            // a web page has to be read first to find its video; rtsp, rtmp and media files play directly
            if (url.startsWith("http", ignoreCase = true) && !looksPlayable(url)) return Streamer.watch(ctx, url)
            play(listOf(Station(url.substringAfter("://"), url)), 0)
        }
        findViewById<View>(R.id.open).setOnClickListener { open() }
        val sites = findViewById<ChipGroup>(R.id.sites)
        BROWSER_SITES.forEach { (name, url) ->
            sites.addView(Chip(ctx, null, com.google.android.material.R.attr.chipStyle).apply {
                text = name
                setOnClickListener { BrowserActivity.open(ctx, url) }
            })
        }
        val free = findViewById<LinearLayout>(R.id.freeRow)
        val unit = resources.displayMetrics.density
        FREE_CATALOGS.forEach {
            free.addView(catalogCard(ctx, it, compact = true), LinearLayout.LayoutParams((150 * unit).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = (8 * unit).toInt() })
        }
        findViewById<View>(R.id.save).setOnClickListener {
            val url = firstUrl(input.text) ?: return@setOnClickListener toast("Paste a link first")
            startActivity(
                Intent(ctx, GrabActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, url)
            )
        }
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_GO) open()
            action == EditorInfo.IME_ACTION_GO
        }
    }

    override fun onResume() {
        super.onResume()
        show()
    }

    private fun show() {
        val sections = findViewById<LinearLayout>(R.id.sections)
        sections.removeAllViews()
        val history = Saved.list(ctx, "history")
        section(sections, "Continue watching", history.filter { Resume.get(ctx, it.url) > 0 }.take(5))
        section(sections, "Favourite channels", Saved.list(ctx, "favourites").take(10))
        section(sections, "Favourite stations", Saved.list(ctx, "radio").take(10))
        section(sections, "Recently played", history.take(10))
        findViewById<View>(R.id.welcome).visibility = if (sections.childCount == 0) View.VISIBLE else View.GONE
    }

    private fun section(parent: LinearLayout, title: String, items: List<Station>) {
        if (items.isEmpty()) return
        parent.addView(TextView(ctx).apply {
            text = title
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            setPadding(16, 40, 16, 8)
        })
        items.forEachIndexed { i, station ->
            val row = stationRow(parent)
            val onPhone = isLocal(station.url)
            val shown = if (onPhone) station.copy(details = "On this phone") else station
            bindStation(row, shown, if (onPhone) R.drawable.ic_play else R.drawable.ic_tv, null, null)
            row.setOnClickListener { play(items, i) }
            parent.addView(row)
        }
    }

    private fun play(list: List<Station>, index: Int) =
        PlayQueue.play(ctx, list.map { Uri.parse(it.url) to it.name }, index)
}
