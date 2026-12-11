package com.vtoxi.streamqube

import android.app.Activity
import android.net.Uri
import android.view.View
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player

/** Chromecast needs Google Play services, which this flavor leaves out: no button, and never connected. */
@Suppress("UNUSED_PARAMETER")
class CastSupport {
    val player: Player? get() = null
    val casting: Boolean get() = false

    fun start(activity: Activity, addButton: (View) -> Unit, onConnected: () -> Unit, onDisconnected: () -> Unit) = Unit
    fun play(uri: Uri, metadata: MediaMetadata, position: Long) = Unit
    fun release() = Unit
}
