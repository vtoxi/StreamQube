package com.vtoxi.streamqube

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService
import android.widget.RemoteViews

/** Opens the download sheet for whatever link is on the clipboard. */
private fun grabIntent(context: Context) =
    Intent(context, GrabActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

/** Home-screen widget: download the copied link, open the browser, or open Downloads. */
class DownloadWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val views = RemoteViews(context.packageName, R.layout.widget).apply {
            setOnClickPendingIntent(R.id.widgetDownload, PendingIntent.getActivity(context, 10, grabIntent(context), flags))
            setOnClickPendingIntent(
                R.id.widgetBrowse,
                PendingIntent.getActivity(context, 11, Intent(context, BrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags)
            )
            setOnClickPendingIntent(
                R.id.widgetOpen,
                PendingIntent.getActivity(context, 12, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags)
            )
        }
        ids.forEach { manager.updateAppWidget(it, views) }
    }
}

/** Quick Settings tile: one tap downloads the copied link. */
class DownloadTile : TileService() {
    override fun onClick() {
        super.onClick()
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 13, grabIntent(this), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(grabIntent(this))
        }
    }
}
