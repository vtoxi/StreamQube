package com.vtoxi.streamqube

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.color.MaterialColors

/** Everything that is not watching, downloading or browsing your files, as one labelled list. */
class ToolsFragment : Screen(R.layout.fragment_tools) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        section("Find and save")
        row(R.drawable.ic_web, "Browse sites", "Open a site and save what you see", BrowserActivity::class.java)
        row(R.drawable.ic_tv, "Free movies and TV", "Legal free films and shows to watch", FreeCatalogsActivity::class.java)
        row(R.drawable.ic_chat, "WhatsApp statuses", "Keep statuses before they disappear", StatusActivity::class.java)
        row(R.drawable.ic_person, "Following", "Save new videos from channels by themselves", FollowingActivity::class.java)
        section("Your files")
        row(R.drawable.ic_lock, "Vault", "Private files behind a PIN", VaultActivity::class.java)
        row(R.drawable.ic_folder, "File manager", "Every folder on this phone", FilesActivity::class.java)
        row(R.drawable.ic_play, "Videos from other apps", "Find videos that other apps keep hidden", FindVideosActivity::class.java)
        section("Share and tidy up")
        row(R.drawable.ic_stream, "Wi-Fi transfer", "Move files to and from a computer", TransferActivity::class.java)
        row(R.drawable.ic_refresh, "Clean up", "Find duplicates and big files", CleanerActivity::class.java)
    }

    private fun section(title: String) {
        val list = findViewById<LinearLayout>(R.id.toolList)
        val unit = resources.displayMetrics.density
        list.addView(TextView(ctx).apply {
            text = title
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            setTextColor(MaterialColors.getColor(list, androidx.appcompat.R.attr.colorPrimary))
            setPadding((16 * unit).toInt(), (20 * unit).toInt(), 0, (4 * unit).toInt())
            isAccessibilityHeading = true
        })
    }

    private fun row(icon: Int, title: String, subtitle: String, screen: Class<out Activity>) {
        val list = findViewById<LinearLayout>(R.id.toolList)
        val item = layoutInflater.inflate(R.layout.row, list, false)
        val unit = resources.displayMetrics.density
        item.minimumHeight = (68 * unit).toInt()
        item.findViewById<ImageView>(R.id.icon).apply {
            val side = (44 * unit).toInt()
            layoutParams = layoutParams.apply { width = side; height = side }
            setBackgroundResource(R.drawable.thumb)
            backgroundTintList = android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(list, com.google.android.material.R.attr.colorSecondaryContainer)
            )
            scaleType = ImageView.ScaleType.CENTER
            setImageResource(icon)
        }
        item.findViewById<TextView>(R.id.title).text = title
        item.findViewById<TextView>(R.id.subtitle).text = subtitle
        item.setOnClickListener { startActivity(Intent(ctx, screen)) }
        list.addView(item)
    }
}
