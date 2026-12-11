package com.vtoxi.streamqube

import android.app.Activity
import android.net.Uri
import android.view.View
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.mediarouter.app.MediaRouteButton
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext

/** Chromecast, when Google Play services and a Cast device are around. The foss flavor has an empty twin of this class. */
class CastSupport {
    private var cast: CastPlayer? = null

    /** The player on the TV, once [start] found Google Play services. */
    val player: Player? get() = cast
    val casting: Boolean get() = cast?.isCastSessionAvailable == true

    /** Hands a Cast button to [addButton]; does nothing on phones without Google Play services. */
    fun start(activity: Activity, addButton: (View) -> Unit, onConnected: () -> Unit, onDisconnected: () -> Unit) {
        @Suppress("DEPRECATION")
        val context = runCatching { CastContext.getSharedInstance(activity) }.getOrNull() ?: return
        val button = MediaRouteButton(activity)
        runCatching { CastButtonFactory.setUpMediaRouteButton(activity.applicationContext, button) }.onFailure { return }
        addButton(button)
        cast = CastPlayer(context).apply {
            setSessionAvailabilityListener(object : SessionAvailabilityListener {
                override fun onCastSessionAvailable() = onConnected()
                override fun onCastSessionUnavailable() = onDisconnected()
            })
        }
    }

    fun play(uri: Uri, metadata: MediaMetadata, position: Long) {
        val cast = cast ?: return
        cast.setMediaItem(
            MediaItem.Builder().setUri(uri).setMimeType(castMimeType(uri.toString())).setMediaMetadata(metadata).build(), position
        )
        cast.playWhenReady = true
        cast.prepare()
    }

    fun release() {
        cast?.setSessionAvailabilityListener(null)
        cast?.release()
        cast = null
    }
}
