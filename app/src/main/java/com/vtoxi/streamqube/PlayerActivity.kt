package com.vtoxi.streamqube

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.format.DateUtils
import android.util.Rational
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import android.provider.Settings
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.common.util.concurrent.ListenableFuture
import kotlin.math.abs
import kotlin.math.roundToInt

/** Hands the playlist to the player without squeezing it through an Intent. */
object PlayQueue {
    var items: List<Pair<Uri, String>> = emptyList()
    /** Separate sound tracks of web streams, by video address. */
    var audio: Map<String, Uri> = emptyMap()
    var start = 0

    /** [private] keeps it out of Recently played, for files from the vault. */
    fun play(context: Context, list: List<Pair<Uri, String>>, index: Int, private: Boolean = false) {
        if (!private) list.getOrNull(index)?.let { Saved.add(context, "history", Station(it.second, it.first.toString())) }
        val from = (index - 100).coerceAtLeast(0)
        items = list.subList(from, (index + 100).coerceAtMost(list.size))
        start = index - from
        context.startActivity(
            Intent(context, PlayerActivity::class.java).putExtra("new", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

/** Seek target for a horizontal drag: a full screen width covers up to two minutes. */
fun dragSeek(from: Long, fraction: Float, duration: Long): Long =
    (from + (fraction * 120_000).toLong()).coerceIn(0L, duration.coerceAtLeast(0L))

private const val PIP_ACTION = "com.vtoxi.streamqube.PIP"

class PlayerActivity : AppCompatActivity() {
    private lateinit var playerView: PlayerView
    private lateinit var hud: View
    private lateinit var topBar: View
    private lateinit var unlock: View
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var player: MediaController? = null
    private val handler = Handler(Looper.getMainLooper())
    private val hideHud = Runnable { hud.visibility = View.GONE }

    private var locked = false
    private var zoom = 1f
    private var resizeIndex = 0
    private var repeatFrom = C.TIME_UNSET
    private var repeatTo = C.TIME_UNSET
    private val prefs by lazy { getSharedPreferences("prism", MODE_PRIVATE) }
    private var backgroundPlay
        get() = prefs.getBoolean("background", true)
        set(value) = prefs.edit().putBoolean("background", value).apply()

    private val pickSubtitle = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(::addSubtitle)
    }

    private val repeatWatcher = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (repeatTo != C.TIME_UNSET && p.currentPosition >= repeatTo) p.seekTo(repeatFrom)
            handler.postDelayed(this, 200)
        }
    }

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            clearRepeat()
            showTitle()
            findViewById<View>(R.id.retry).visibility = View.GONE
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) = updatePip()
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            Toast.makeText(this@PlayerActivity, "Cannot play this: ${error.errorCodeName}", Toast.LENGTH_LONG).show()
            findViewById<View>(R.id.retry).visibility = View.VISIBLE
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            playerView.keepScreenOn = isPlaying && isVideo()
            updatePip()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        playerView = findViewById(R.id.player)
        hud = findViewById(R.id.hud)
        topBar = findViewById(R.id.topBar)
        unlock = findViewById(R.id.unlock)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        immersive()
        ViewCompat.setOnApplyWindowInsetsListener(topBar) { v, insets ->
            val bars = insets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            // the space below the buttons is where the dark fade ends
            v.setPadding(bars.left, bars.top, bars.right, (24 * resources.displayMetrics.density).toInt())
            insets
        }

        playerView.setShowSubtitleButton(true)
        playerView.setShowShuffleButton(true)
        playerView.setRepeatToggleModes(
            androidx.media3.common.util.RepeatModeUtil.REPEAT_TOGGLE_MODE_ONE or
                androidx.media3.common.util.RepeatModeUtil.REPEAT_TOGGLE_MODE_ALL
        )
        // without its staged animation the bottom controls come and go at the same moment as the top bar
        playerView.setControllerAnimationEnabled(false)
        playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
            topBar.visibility = if (visibility == View.VISIBLE && !locked) View.VISIBLE else View.GONE
        })
        setUpGestures()

        findViewById<View>(R.id.back).setOnClickListener { finish() }
        findViewById<View>(R.id.queue).setOnClickListener { showQueue() }
        findViewById<View>(R.id.retry).setOnClickListener {
            it.visibility = View.GONE
            player?.prepare()
            player?.play()
        }
        findViewById<View>(R.id.lock).setOnClickListener { setLocked(true) }
        unlock.setOnClickListener { setLocked(false) }
        findViewById<View>(R.id.rotate).setOnClickListener {
            requestedOrientation =
                if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        findViewById<View>(R.id.aspect).setOnClickListener { nextAspect() }
        findViewById<View>(R.id.pip).setOnClickListener { enterPip() }
        findViewById<View>(R.id.options).setOnClickListener { showOptions(it) }
        ContextCompat.registerReceiver(this, pipReceiver, IntentFilter(PIP_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
        setUpCast()
    }

    // region casting

    private val cast = CastSupport()

    /** A Cast button in the top bar, where casting is available. */
    private fun setUpCast() {
        val bar = topBar as LinearLayout
        val side = (48 * resources.displayMetrics.density).toInt()
        cast.start(
            this, { button -> bar.addView(button, bar.indexOfChild(findViewById(R.id.options)), LinearLayout.LayoutParams(side, side)) },
            ::startCasting, ::stopCasting
        )
    }

    private fun startCasting() {
        val remote = cast.player ?: return
        val local = player ?: return
        val item = local.currentMediaItem ?: return
        val original = item.requestMetadata.mediaUri ?: Uri.parse(item.mediaId)
        if (item.requestMetadata.extras?.getString(AUDIO) != null) {
            Toast.makeText(this, "This stream cannot be cast. Use Mirror screen in the ⋮ menu.", Toast.LENGTH_LONG).show()
            return
        }
        // phone files are served to the TV over Wi-Fi
        val uri = if (isLocal(original.toString())) {
            LanServer.castAddress(this, original)?.let(Uri::parse) ?: run {
                Toast.makeText(this, "Connect the phone to the same Wi-Fi as the TV.", Toast.LENGTH_LONG).show()
                return
            }
        } else original
        val position = if (local.isCurrentMediaItemLive) C.TIME_UNSET else local.currentPosition
        local.pause()
        cast.play(uri, item.mediaMetadata, if (position == C.TIME_UNSET) 0 else position)
        playerView.player = remote
        show("Playing on the TV")
    }

    private fun stopCasting() {
        val position = cast.player?.currentPosition ?: return
        val local = player ?: return
        playerView.player = local
        if (!local.isCurrentMediaItemLive && position > 0) local.seekTo(position)
        local.play()
    }


    override fun onDestroy() {
        unregisterReceiver(pipReceiver)
        cast.release()
        super.onDestroy()
    }

    // endregion

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        player?.let(::load)
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            if (controllerFuture !== future || future.isCancelled) return@addListener
            val controller = runCatching { future.get() }.getOrNull() ?: return@addListener finish()
            player = controller
            playerView.player = if (cast.casting) cast.player else controller
            controller.addListener(listener)
            load(controller)
            handler.post(repeatWatcher)
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStop() {
        super.onStop()
        // closing the picture-in-picture window also lands here; the screen going off does not close it
        val closedPip = Build.isClosingPip(this)
        if (closedPip || !backgroundPlay) player?.pause()
        handler.removeCallbacks(repeatWatcher)
        player?.removeListener(listener)
        playerView.player = null
        player = null
        controllerFuture?.let(MediaController::releaseFuture)
        controllerFuture = null
    }

    /** Starts what was asked for; with nothing new it simply shows what is already playing. */
    private fun load(controller: MediaController) {
        val external = intent.data.takeIf { intent.action == Intent.ACTION_VIEW }
        val queue = when {
            external != null -> listOf(external to displayName(external))
            intent.getBooleanExtra("new", false) -> PlayQueue.items
            else -> emptyList()
        }
        if (queue.isNotEmpty()) {
            val start = if (external != null) 0 else PlayQueue.start.coerceIn(queue.indices)
            controller.setMediaItems(
                // the newest subtitle downloaded for a video loads with it
                queue.map { mediaItem(it.first, it.second, Subtitles.forVideo(this, it.first).firstOrNull(), PlayQueue.audio[it.first.toString()]) }, start, Resume.get(this, queue[start].first.toString())
            )
            controller.prepare()
            controller.play()
            intent.removeExtra("new")
            intent.action = null
        } else if (controller.mediaItemCount == 0) {
            finish()
            return
        }
        showTitle()
        updatePip()
    }

    private fun displayName(uri: Uri): String = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment.orEmpty()

    private fun showTitle() {
        findViewById<TextView>(R.id.title).text = player?.currentMediaItem?.mediaMetadata?.title
    }

    private fun isVideo() = (player?.videoSize?.width ?: 0) > 0

    // region gestures

    private fun setUpGestures() {
        val audio = getSystemService(AudioManager::class.java)
        val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        var mode = 0 // 0 undecided, 1 seek, 2 volume, 3 brightness
        var startPosition = 0L
        var startVolume = 0
        var startBrightness = 0.5f
        var target = C.TIME_UNSET
        var fast = false
        var speedBefore = 1f
        var skipSide = 0
        var skipped = 0
        var skippedAt = 0L

        /** Double-taps in quick succession on one side add up: 10 s, 20 s, 30 s. */
        fun skip(side: Int) {
            val p = player ?: return
            if (side < 0) p.seekBack() else p.seekForward()
            val now = android.os.SystemClock.uptimeMillis()
            skipped = if (side == skipSide && now - skippedAt < 1200) skipped + 10 else 10
            skipSide = side
            skippedAt = now
            showSkip(side, skipped)
        }

        val taps = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                mode = 0
                target = C.TIME_UNSET
                startPosition = player?.currentPosition ?: 0
                startVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                startBrightness = window.attributes.screenBrightness.takeIf { it >= 0 } ?: phoneBrightness()
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (locked) unlock.visibility = if (unlock.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                else if (playerView.isControllerFullyVisible) playerView.hideController()
                else playerView.showController()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val p = player ?: return true
                if (locked) return true
                when {
                    e.x < playerView.width / 3f -> skip(-1)
                    e.x > playerView.width * 2f / 3f -> skip(1)
                    p.isPlaying -> p.pause()
                    else -> p.play()
                }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                val p = player ?: return
                if (locked || !p.isPlaying) return
                fast = true
                speedBefore = p.playbackParameters.speed
                p.setPlaybackSpeed(2f)
                show("2×")
                // stays until the finger lifts
                handler.removeCallbacks(hideHud)
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                val p = player ?: return true
                val start = e1 ?: return true
                if (locked || e2.pointerCount > 1 || fast) return true
                // the screen edges belong to Android's own gestures
                if (start.y < playerView.height * 0.08f) return true
                val dx = e2.x - start.x
                val dy = start.y - e2.y
                if (mode == 0) mode = when {
                    abs(dx) > abs(dy) -> 1
                    start.x > playerView.width / 2f -> 2
                    else -> 3
                }
                when (mode) {
                    1 -> {
                        // a live stream has no length to move along
                        if (!p.isCurrentMediaItemSeekable || p.duration <= 0) return true
                        target = dragSeek(startPosition, dx / playerView.width, p.duration)
                        val delta = target - startPosition
                        show("${time(target)} / ${time(p.duration)}\n${if (delta < 0) "−" else "+"}${time(abs(delta))}")
                    }
                    2 -> {
                        val volume = (startVolume + dy / (playerView.height * 0.7f) * maxVolume).roundToInt().coerceIn(0, maxVolume)
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0)
                        val percent = volume * 100 / maxVolume
                        show("$percent%", R.drawable.ic_volume, percent, "Volume")
                    }
                    3 -> {
                        val level = (startBrightness + dy / (playerView.height * 0.7f)).coerceIn(0.01f, 1f)
                        window.attributes = window.attributes.apply { screenBrightness = level }
                        val percent = (level * 100).roundToInt()
                        show("$percent%", R.drawable.ic_brightness, percent, "Brightness")
                    }
                }
                return true
            }
        })

        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (locked) return true
                zoom = (zoom * detector.scaleFactor).coerceIn(1f, 4f)
                applyZoom()
                show("Zoom ${(zoom * 100).roundToInt()}%")
                return true
            }
        })

        playerView.setOnTouchListener { _, event ->
            pinch.onTouchEvent(event)
            // a drag that turns into a pinch no longer seeks
            if (event.pointerCount > 1) target = C.TIME_UNSET
            if (!pinch.isInProgress) taps.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                if (fast) {
                    player?.setPlaybackSpeed(speedBefore)
                    fast = false
                    hud.visibility = View.GONE
                }
                if (mode == 1 && target != C.TIME_UNSET) player?.seekTo(target)
                mode = 0
            }
            true
        }
    }

    private fun applyZoom() {
        playerView.videoSurfaceView?.apply {
            scaleX = zoom
            scaleY = zoom
        }
    }

    /** The small card in the middle, with an icon and a level bar when there is a [percent]. */
    private fun show(text: String, icon: Int = 0, percent: Int = -1, label: String? = null) {
        findViewById<TextView>(R.id.hudText).apply {
            this.text = text
            contentDescription = label?.let { "$it $text" }
        }
        findViewById<ImageView>(R.id.hudIcon).apply {
            visibility = if (icon == 0) View.GONE else View.VISIBLE
            if (icon != 0) setImageResource(icon)
        }
        findViewById<LinearProgressIndicator>(R.id.hudBar).apply {
            visibility = if (percent < 0) View.GONE else View.VISIBLE
            if (percent >= 0) progress = percent
        }
        hud.visibility = View.VISIBLE
        handler.removeCallbacks(hideHud)
        handler.postDelayed(hideHud, 1000)
    }

    private val hideSkip = Runnable {
        findViewById<View>(R.id.seekLeft).visibility = View.GONE
        findViewById<View>(R.id.seekRight).visibility = View.GONE
    }

    private fun showSkip(side: Int, seconds: Int) {
        hideSkip.run()
        findViewById<TextView>(if (side < 0) R.id.seekLeft else R.id.seekRight).apply {
            text = "${if (side < 0) "−" else "+"}$seconds s"
            visibility = View.VISIBLE
        }
        handler.removeCallbacks(hideSkip)
        handler.postDelayed(hideSkip, 1000)
    }

    /** The phone's own brightness, where a swipe starts from before this screen has set one. */
    private fun phoneBrightness(): Float =
        runCatching { Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f).coerceIn(0.01f, 1f)

    private fun time(ms: Long) = DateUtils.formatElapsedTime(ms.coerceAtLeast(0) / 1000)

    // endregion

    private fun setLocked(value: Boolean) {
        locked = value
        playerView.useController = !value
        unlock.visibility = if (value) View.VISIBLE else View.GONE
        if (value) {
            topBar.visibility = View.GONE
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
            show("Screen locked")
        } else {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            playerView.showController()
        }
    }

    private fun nextAspect() {
        val modes = listOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT to "Fit",
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Crop",
            AspectRatioFrameLayout.RESIZE_MODE_FILL to "Stretch"
        )
        resizeIndex = (resizeIndex + 1) % modes.size
        playerView.resizeMode = modes[resizeIndex].first
        zoom = 1f
        applyZoom()
        show(modes[resizeIndex].second)
    }

    /** The channel or file list being played, to jump anywhere in it. */
    private fun showQueue() {
        val p = player ?: return
        val titles = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaMetadata.title.toString() }
        searchPick(this, "Playing from this list", titles) { i ->
            player?.seekTo(i, 0)
            player?.prepare()
            player?.play()
        }
    }

    private fun showOptions(anchor: View) {
        PopupMenu(this, anchor).apply {
            val speed = menu.add("Playback speed")
            val subtitle = menu.add("Open subtitle file")
            val findSubtitle = menu.add("Find subtitles online")
            val savedSubtitles = menu.add("Subtitles for this video")
            val repeat = menu.add(
                when {
                    repeatFrom == C.TIME_UNSET -> "A-B repeat: set start"
                    repeatTo == C.TIME_UNSET -> "A-B repeat: set end"
                    else -> "A-B repeat: clear"
                }
            )
            val timer = menu.add("Sleep timer")
            val equalizer = menu.add("Equalizer")
            val background = menu.add("Background play").setCheckable(true).setChecked(backgroundPlay)
            val mirror = menu.add("Mirror screen to TV")
            val current = player?.currentMediaItem
            val address = current?.let { it.requestMetadata.mediaUri ?: Uri.parse(it.mediaId) }?.toString().orEmpty()
            val recordable = address.isNotEmpty() && !isLocal(address) && current?.requestMetadata?.extras?.getString(AUDIO) == null
            val record = if (RecordService.recording) menu.add("Stop recording")
            else if (recordable) menu.add("Record this stream") else null
            setOnMenuItemClickListener {
                when (it) {
                    speed -> chooseSpeed()
                    subtitle -> pickSubtitle.launch(arrayOf("*/*"))
                    findSubtitle -> findSubtitles()
                    savedSubtitles -> showSubtitles()
                    repeat -> markRepeat()
                    timer -> chooseSleep()
                    equalizer -> openEqualizer()
                    background -> backgroundPlay = !backgroundPlay
                    record -> if (RecordService.recording) {
                        RecordService.stop(this@PlayerActivity)
                        show("Saving the recording…")
                    } else {
                        RecordService.start(this@PlayerActivity, address, current?.mediaMetadata?.title?.toString().orEmpty())
                        show("Recording. Stop it here or from the notification.")
                    }
                    mirror -> runCatching { startActivity(Intent(Settings.ACTION_CAST_SETTINGS)) }
                        .onFailure { show("This phone has no screen casting setting") }
                }
                true
            }
            show()
        }
    }

    private fun chooseSpeed() {
        val speeds = floatArrayOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 3f)
        val current = speeds.indexOfFirst { it == player?.playbackParameters?.speed }
        MaterialAlertDialogBuilder(this)
            .setTitle("Playback speed")
            .setSingleChoiceItems(speeds.map { "$it×" }.toTypedArray(), current) { dialog, i ->
                player?.setPlaybackSpeed(speeds[i])
                dialog.dismiss()
            }
            .show()
    }

    private fun chooseSleep() {
        val minutes = intArrayOf(0, 10, 20, 30, 45, 60, 90)
        MaterialAlertDialogBuilder(this)
            .setTitle("Pause after")
            .setItems(minutes.map { if (it == 0) "Off" else "$it minutes" }.toTypedArray()) { _, i ->
                PlaybackService.sleepIn(minutes[i])
                show(if (minutes[i] == 0) "Sleep timer off" else "Pausing in ${minutes[i]} minutes")
            }
            .show()
    }

    private fun markRepeat() {
        val position = player?.currentPosition ?: return
        when {
            repeatFrom == C.TIME_UNSET -> {
                repeatFrom = position
                show("A at ${time(position)}")
            }
            repeatTo == C.TIME_UNSET && position > repeatFrom + 500 -> {
                repeatTo = position
                show("Repeating ${time(repeatFrom)} to ${time(repeatTo)}")
            }
            else -> {
                clearRepeat()
                show("A-B repeat off")
            }
        }
    }

    private fun clearRepeat() {
        repeatFrom = C.TIME_UNSET
        repeatTo = C.TIME_UNSET
    }

    private fun openEqualizer() {
        val panel = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
            .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, PlaybackService.audioSession)
            .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(panel, 7)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "This phone has no equalizer panel", Toast.LENGTH_LONG).show()
        }
    }

    private var replacing: Uri? = null

    private fun currentVideo(): Uri? = player?.currentMediaItem?.let { it.requestMetadata.mediaUri ?: Uri.parse(it.mediaId) }

    /** Searches OpenSubtitles by the video's name and language; the chosen file is kept beside the video and shown. */
    private fun findSubtitles() {
        val video = currentVideo() ?: return
        val unit = resources.displayMetrics.density
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((20 * unit).toInt(), (8 * unit).toInt(), (20 * unit).toInt(), 0)
        }
        val words = android.widget.EditText(this).apply {
            setText(Subtitles.query(player?.currentMediaItem?.mediaMetadata?.title?.toString() ?: Subtitles.name(this@PlayerActivity, video)))
            hint = "Movie or show name"
            isSingleLine = true
        }
        val languages = Subtitles.LANGUAGES.keys.toList()
        val language = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@PlayerActivity, android.R.layout.simple_spinner_dropdown_item, languages)
            setSelection(languages.indexOf(getSharedPreferences("prism", MODE_PRIVATE).getString("subtitleLanguage", "English")).coerceAtLeast(0))
        }
        box.addView(words)
        box.addView(language)
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Find subtitles")
            .setView(box)
            .setPositiveButton("Search") { _, _ ->
                val chosen = languages[language.selectedItemPosition]
                getSharedPreferences("prism", MODE_PRIVATE).edit().putString("subtitleLanguage", chosen).apply()
                show("Searching…")
                kotlin.concurrent.thread {
                    val found = runCatching { Subtitles.search(words.text.toString(), Subtitles.LANGUAGES.getValue(chosen)) }
                    runOnUiThread {
                        val results = found.getOrNull()
                        when {
                            results == null -> show("Search failed: ${found.exceptionOrNull()?.message}")
                            results.isEmpty() -> show("No $chosen subtitles found. Try a shorter name.")
                            else -> searchPick(this, "Pick a subtitle", results.map { it.label }) { i -> downloadSubtitle(video, results[i]) }
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun downloadSubtitle(video: Uri, result: Subtitles.Result) {
        show("Downloading subtitle…")
        kotlin.concurrent.thread {
            val saved = runCatching { Subtitles.download(this, video, result) }
            runOnUiThread {
                saved.onSuccess {
                    replacing?.takeIf { old -> old != it }?.let { old -> Subtitles.delete(this, video, old) }
                    replacing = null
                    addSubtitle(it)
                }.onFailure { show("Could not download: ${it.message}") }
            }
        }
    }

    /** The subtitles kept for this video: use one, delete it, or replace it with another download. */
    private fun showSubtitles() {
        val video = currentVideo() ?: return
        val list = Subtitles.forVideo(this, video)
        if (list.isEmpty()) return show("No subtitles saved for this video")
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Subtitles for this video")
            .setItems(list.map { Subtitles.name(this, it) }.toTypedArray()) { _, i ->
                val subtitle = list[i]
                com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                    .setTitle(Subtitles.name(this, subtitle))
                    .setPositiveButton("Use") { _, _ -> addSubtitle(subtitle) }
                    .setNeutralButton("Replace") { _, _ ->
                        // removed only once the new one has downloaded
                        replacing = subtitle
                        findSubtitles()
                    }
                    .setNegativeButton("Delete") { _, _ ->
                        Subtitles.delete(this, video, subtitle)
                        addSubtitle(Subtitles.forVideo(this, video).firstOrNull())
                    }
                    .show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun addSubtitle(uri: Uri?) {
        // the picker returns after onStop released the controller, so wait for the new one
        val future = controllerFuture ?: return
        future.addListener({
            val p = player ?: return@addListener
            val current = p.currentMediaItem ?: return@addListener
            val position = p.currentPosition
            val source = current.requestMetadata.mediaUri ?: Uri.parse(current.mediaId)
            p.replaceMediaItem(
                p.currentMediaItemIndex, mediaItem(
                    source, current.mediaMetadata.title.toString(), uri,
                    current.requestMetadata.extras?.getString(AUDIO)?.let(Uri::parse)
                )
            )
            p.seekTo(position)
            show(if (uri == null) "Subtitles removed" else "Subtitles added")
        }, ContextCompat.getMainExecutor(this))
    }

    // region picture in picture

    private fun pipParams(): PictureInPictureParams {
        val size = player?.videoSize
        val ratio = if (size != null && size.width > 0 && size.height > 0)
            (size.width.toFloat() / size.height).coerceIn(0.45f, 2.35f) else 16f / 9f
        val builder = PictureInPictureParams.Builder().setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
        builder.setActions(pipActions())
        if (android.os.Build.VERSION.SDK_INT >= 31) builder.setAutoEnterEnabled(isVideo() && player?.isPlaying == true)
        return builder.build()
    }

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val p = player ?: return
            when (intent.getIntExtra("do", 0)) {
                1 -> p.seekBack()
                2 -> if (p.isPlaying) p.pause() else p.play()
                3 -> p.seekForward()
            }
        }
    }

    private fun pipActions(): List<RemoteAction> {
        fun action(what: Int, icon: Int, label: String): RemoteAction {
            val intent = Intent(PIP_ACTION).setPackage(packageName).putExtra("do", what)
            val pending = PendingIntent.getBroadcast(this, what, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return RemoteAction(Icon.createWithResource(this, icon), label, label, pending)
        }
        val playing = player?.isPlaying == true
        return listOf(
            action(1, R.drawable.ic_badge_back, "Back 10 seconds"),
            action(2, if (playing) R.drawable.ic_badge_pause else R.drawable.ic_badge_play, if (playing) "Pause" else "Play"),
            action(3, R.drawable.ic_badge_forward, "Forward 10 seconds"),
        )
    }

    private fun updatePip() {
        runCatching { setPictureInPictureParams(pipParams()) }
    }

    private fun enterPip() {
        if (!isVideo()) return show("Picture-in-picture is for video")
        runCatching { enterPictureInPictureMode(pipParams()) }.onFailure { show("Picture-in-picture is not available") }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // newer versions enter by themselves through setAutoEnterEnabled
        if (android.os.Build.VERSION.SDK_INT < 31 && isVideo() && player?.isPlaying == true) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        playerView.useController = !isInPictureInPictureMode && !locked
        if (isInPictureInPictureMode) {
            topBar.visibility = View.GONE
            unlock.visibility = View.GONE
            hud.visibility = View.GONE
            hideSkip.run()
        }
    }

    // endregion

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
    }

    private fun immersive() {
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private object Build {
        /** onStop while still marked as picture-in-picture, with the screen on, means the user closed it. */
        fun isClosingPip(activity: PlayerActivity): Boolean =
            activity.isInPictureInPictureMode &&
                activity.getSystemService(android.os.PowerManager::class.java).isInteractive
    }
}
