package com.vtoxi.streamqube

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * A plea to speak up for sideloading (keepandroidopen.org). It only opens web pages the user picks;
 * nothing is sent from the app. It waits until the second launch, can be put off, and can be hidden for good.
 */
object KeepAndroidOpen {
    private const val SITE = "https://keepandroidopen.org/"
    private const val ACT = "https://keepandroidopen.org/cta/"
    private const val DAY = 24L * 60 * 60 * 1000

    private fun prefs(context: Context) = context.getSharedPreferences("prism", Context.MODE_PRIVATE)

    /** Called once per app start; shows the notice when it is due. */
    fun maybeShow(activity: Activity) {
        val prefs = prefs(activity)
        if (prefs.getBoolean("kaoHidden", false)) return
        val opens = prefs.getInt("kaoOpens", 0) + 1
        prefs.edit().putInt("kaoOpens", opens).apply()
        if (opens < 2 || System.currentTimeMillis() < prefs.getLong("kaoNext", 0)) return
        show(activity, fromSettings = false)
    }

    fun show(activity: Activity, fromSettings: Boolean) {
        val unit = activity.resources.displayMetrics.density
        val pad = (24 * unit).toInt()
        val text = TextView(activity).apply {
            text = "StreamQube is free, has no ads and doesn't track you. You could install it because Android still lets " +
                "you choose your own apps.\n\n" +
                "Google plans to change that: apps from developers who don't register with Google, pay a fee and hand over " +
                "government ID would be blocked on certified Android phones, even apps you install yourself. Small " +
                "independent apps like this one, and app stores like F-Droid, may simply stop working on your phone.\n\n" +
                "It's your phone. Regulators listen when ordinary people write to them, and it only takes a few minutes. " +
                "Please add your voice: it genuinely makes a difference."
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        }
        val box = CheckBox(activity).apply { setText("Don't show this again") }
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (8 * unit).toInt(), pad, 0)
            addView(text)
            if (!fromSettings) addView(box)
        }
        fun later(days: Long) {
            val edit = prefs(activity).edit().putLong("kaoNext", System.currentTimeMillis() + days * DAY)
            if (box.isChecked) edit.putBoolean("kaoHidden", true)
            edit.apply()
        }
        fun open(url: String) = runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        MaterialAlertDialogBuilder(activity)
            .setTitle("Help keep Android open")
            .setView(android.widget.ScrollView(activity).apply { addView(layout) })
            .setPositiveButton("Speak up") { _, _ ->
                // they acted, so the notice has done its job
                prefs(activity).edit().putBoolean("kaoHidden", true).apply()
                open(ACT)
            }
            .setNeutralButton("Learn more") { _, _ ->
                later(3)
                open(SITE)
            }
            .setNegativeButton(if (fromSettings) "Close" else "Not now") { _, _ -> later(14) }
            .setOnCancelListener { later(14) }
            .show()
    }
}
