package com.vtoxi.streamqube

import android.app.Application
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.color.DynamicColors

/** Applies the chosen theme before any screen is created; dark unless changed. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        apply(theme(this))
        // Material You: colours follow the wallpaper on Android 12 and later
        DynamicColors.applyToActivitiesIfAvailable(this)
        Thread { Engine.autoUpdate(this) }.apply { isDaemon = true }.start()
        runCatching { Follow.schedule(this) }
    }

    companion object {
        fun theme(context: Context): Int = context.getSharedPreferences("prism", Context.MODE_PRIVATE).getInt("theme", 0)

        fun setTheme(context: Context, choice: Int) {
            context.getSharedPreferences("prism", Context.MODE_PRIVATE).edit().putInt("theme", choice).apply()
            apply(choice)
        }

        private fun apply(choice: Int) = AppCompatDelegate.setDefaultNightMode(
            when (choice) {
                1 -> AppCompatDelegate.MODE_NIGHT_NO
                2 -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                else -> AppCompatDelegate.MODE_NIGHT_YES
            }
        )
    }
}
