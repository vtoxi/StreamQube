package com.vtoxi.streamqube

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

private const val SUBTITLE = "subtitle"
const val AUDIO = "audio"

/** A queue entry that survives the trip from the screen to the playback service. */
fun mediaItem(uri: Uri, title: String, subtitle: Uri? = null, audio: Uri? = null): MediaItem {
    val extras = Bundle().apply {
        subtitle?.let { putString(SUBTITLE, it.toString()) }
        audio?.let { putString(AUDIO, it.toString()) }
    }
    return MediaItem.Builder()
        .setMediaId(uri.toString())
        .setUri(uri)
        .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle(title).build())
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).setExtras(extras).build())
        .build()
}

private fun restore(item: MediaItem): MediaItem {
    val uri = item.requestMetadata.mediaUri ?: Uri.parse(item.mediaId)
    val builder = item.buildUpon().setUri(uri)
    // playlist addresses often hide the .m3u8 behind a query, where it is not detected by itself
    if (".m3u8" in uri.toString()) builder.setMimeType(MimeTypes.APPLICATION_M3U8)
    item.requestMetadata.extras?.getString(SUBTITLE)?.let {
        val mime = when (Uri.decode(it).substringAfterLast('.').lowercase()) {
            "vtt" -> MimeTypes.TEXT_VTT
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "ttml", "xml" -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.APPLICATION_SUBRIP
        }
        builder.setSubtitleConfigurations(
            listOf(
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(it))
                    .setMimeType(mime).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
            )
        )
    }
    // a separate sound track (YouTube streams video and audio apart) travels as the tag
    item.requestMetadata.extras?.getString(AUDIO)?.let { builder.setTag(it) }
    return builder.build()
}

/** Plays items normally, joining a separate audio stream to the video when the item carries one. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class JoiningSourceFactory(context: Context) : androidx.media3.exoplayer.source.MediaSource.Factory {
    private val plain = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(context)
    private val http = androidx.media3.datasource.DefaultHttpDataSource.Factory()
        .setUserAgent(STREAM_AGENT).setAllowCrossProtocolRedirects(true)
    private val files = androidx.media3.datasource.DefaultDataSource.Factory(context, http)

    override fun setDrmSessionManagerProvider(provider: androidx.media3.exoplayer.drm.DrmSessionManagerProvider) =
        apply { plain.setDrmSessionManagerProvider(provider) }

    override fun setLoadErrorHandlingPolicy(policy: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy) =
        apply { plain.setLoadErrorHandlingPolicy(policy) }

    override fun getSupportedTypes(): IntArray = plain.supportedTypes

    override fun createMediaSource(mediaItem: MediaItem): androidx.media3.exoplayer.source.MediaSource {
        val audio = mediaItem.localConfiguration?.tag as? String
            ?: return plain.createMediaSource(mediaItem)
        val video = androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(files).createMediaSource(mediaItem)
        val sound = androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(files)
            .createMediaSource(MediaItem.fromUri(audio))
        return androidx.media3.exoplayer.source.MergingMediaSource(video, sound)
    }
}

/** A file on the phone, as opposed to a stream. */
fun isLocal(id: String) = id.startsWith("content:") || id.startsWith("file:")

/** Where each file was left off. */
object Resume {
    private fun prefs(context: Context) = context.getSharedPreferences("resume", Context.MODE_PRIVATE)

    fun get(context: Context, id: String): Long = prefs(context).getLong(id, 0)

    fun forget(context: Context, id: String) = prefs(context).edit().remove(id).apply()

    /** Positions near the start or end are forgotten, so finished files play from the beginning. */
    fun save(context: Context, id: String, position: Long, duration: Long) {
        val editor = prefs(context).edit()
        if (position < 5_000 || duration > 0 && position > duration - 5_000) editor.remove(id)
        else editor.putLong(id, position)
        editor.apply()
    }
}

/** Owns the player, so audio keeps going when the app is closed or the screen is locked. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val handler = Handler(Looper.getMainLooper())
    private val saver = object : Runnable {
        override fun run() {
            remember()
            handler.postDelayed(this, 5_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(JoiningSourceFactory(this))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true // pause for calls and other players
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                remember()
                if (isPlaying) health(true)
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) = health(false)
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                audioSession = audioSessionId
            }
        })
        audioSession = player.audioSessionId
        val open = PendingIntent.getActivity(this, 0, Intent(this, PlayerActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(object : MediaSession.Callback {
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>
                ): ListenableFuture<MutableList<MediaItem>> =
                    Futures.immediateFuture(mediaItems.map(::restore).toMutableList())
            })
            .build()
        instance = this
        handler.post(saver)
    }

    private fun health(works: Boolean) {
        val id = session?.player?.currentMediaItem?.mediaId ?: return
        if (isLocal(id) || !works && !Health.online(this)) return
        Health.mark(this, id, works)
    }

    private fun remember() {
        val player = session?.player ?: return
        val id = player.currentMediaItem?.mediaId ?: return
        // only files on the phone are resumed; a live stream has no place to go back to
        if (!isLocal(id)) return
        Resume.save(this, id, player.currentPosition, player.duration)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (session?.player?.isPlaying != true) stopSelf()
    }

    override fun onDestroy() {
        remember()
        handler.removeCallbacksAndMessages(null)
        instance = null
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    companion object {
        private var instance: PlaybackService? = null
        var audioSession = 0
            private set

        private val sleep = Runnable { instance?.session?.player?.pause() }

        /** Pauses after the given minutes, even with the screen off; 0 cancels. */
        fun sleepIn(minutes: Int) {
            val handler = instance?.handler ?: return
            handler.removeCallbacks(sleep)
            if (minutes > 0) handler.postDelayed(sleep, minutes * 60_000L)
        }
    }
}
