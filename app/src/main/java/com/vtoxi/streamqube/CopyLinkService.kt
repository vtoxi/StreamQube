package com.vtoxi.streamqube

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

/**
 * Optional, off until the user enables it in Accessibility settings. Shows the floating button for a
 * few seconds after "Copy link" is tapped in a chosen app. It cannot read window content (see
 * res/xml/copy_link_service.xml) and only receives events from the apps listed there.
 */
class CopyLinkService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private var bubble: View? = null
    private val hide = Runnable { remove() }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (BubbleService.running) return
        if (event.packageName?.toString() !in watchedPackages(this)) return
        if (!isCopyLink(event.text + listOfNotNull(event.contentDescription))) return
        if (bubble == null) {
            bubble = addBubble(this, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) { main.post(hide) }
        }
        main.removeCallbacks(hide)
        main.postDelayed(hide, 12_000)
    }

    private fun remove() {
        main.removeCallbacks(hide)
        bubble?.let { getSystemService(WindowManager::class.java).removeView(it) }
        bubble = null
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        remove()
        super.onDestroy()
    }

    companion object {
        /** App name to package names. Keep res/xml/copy_link_service.xml in step. */
        val APPS = linkedMapOf(
            "Instagram" to listOf("com.instagram.android"),
            "Facebook" to listOf("com.facebook.katana", "com.facebook.lite"),
            "TikTok" to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
            "X" to listOf("com.twitter.android"),
            "YouTube" to listOf("com.google.android.youtube"),
            "Snapchat" to listOf("com.snapchat.android"),
            "VK" to listOf("com.vkontakte.android"),
            "Reddit" to listOf("com.reddit.frontpage"),
            "Pinterest" to listOf("com.pinterest"),
        )

        fun watchedApps(context: Context): Set<String> =
            context.getSharedPreferences("prism", Context.MODE_PRIVATE).getStringSet("watched", null) ?: APPS.keys

        fun setWatchedApps(context: Context, apps: Set<String>) =
            context.getSharedPreferences("prism", Context.MODE_PRIVATE).edit().putStringSet("watched", apps).apply()

        private fun watchedPackages(context: Context): List<String> = watchedApps(context).flatMap { APPS[it].orEmpty() }

        fun isEnabled(context: Context): Boolean {
            val mine = ComponentName(context, CopyLinkService::class.java)
            return Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == mine }
        }
    }
}
