package com.vtoxi.streamqube

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.common.util.concurrent.ListenableFuture

/** The five tabs, and a mini player for whatever is playing. */
class MainActivity : AppCompatActivity() {
    private var future: ListenableFuture<MediaController>? = null
    private var player: MediaController? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = showMini()
    }

    private val homeFirst = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            findViewById<BottomNavigationView>(R.id.nav).selectedItemId = R.id.navHome
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val nav = findViewById<BottomNavigationView>(R.id.nav)
        nav.setOnItemSelectedListener {
            show(it.itemId)
            homeFirst.isEnabled = it.itemId != R.id.navHome
            true
        }
        nav.setOnItemReselectedListener {}
        // without an owner it stays below the tabs' own Back handling, also after a restart
        onBackPressedDispatcher.addCallback(homeFirst)
        if (savedInstanceState == null) show(R.id.navHome)
        findViewById<View>(R.id.browser).setOnClickListener { BrowserActivity.open(this) }
        findViewById<View>(R.id.settings).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        findViewById<View>(R.id.mini).setOnClickListener { startActivity(Intent(this, PlayerActivity::class.java)) }
        findViewById<View>(R.id.miniPlay).setOnClickListener {
            player?.let { p ->
                if (p.isPlaying) p.pause() else {
                    p.prepare()
                    p.play()
                }
            }
        }
        findViewById<View>(R.id.miniClose).setOnClickListener {
            player?.stop()
            player?.clearMediaItems()
        }
        // downloads that were stopped with the app continue now that it is open
        if (DownloadService.jobs.isEmpty()) Queue.resume(this)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        if (savedInstanceState == null) KeepAndroidOpen.maybeShow(this)
    }

    /** Each tab is kept when another is opened, so its search, filters and place in the list survive. */
    private fun show(tab: Int) {
        val radio = getSharedPreferences("prism", MODE_PRIVATE).getBoolean("liveRadio", false)
        val tag = when (tab) {
            R.id.navLive -> if (radio) "radio" else "tv"
            R.id.navDownloads -> "downloads"
            R.id.navLibrary -> "library"
            R.id.navTools -> "tools"
            else -> "home"
        }
        val manager = supportFragmentManager
        val change = manager.beginTransaction()
        manager.fragments.filter { it.id == R.id.content && it.tag != tag && !it.isDetached }.forEach { change.detach(it) }
        val kept = manager.findFragmentByTag(tag)
        if (kept != null) change.attach(kept) else change.add(
            R.id.content,
            when (tag) {
                "tv" -> ChannelsFragment.create(radio = false)
                "radio" -> ChannelsFragment.create(radio = true)
                "downloads" -> DownloadsFragment()
                "library" -> LibraryFragment()
                "tools" -> ToolsFragment()
                else -> HomeFragment()
            },
            tag
        )
        change.commitNow()
        showTitle(tab)
    }

    /** Switches the Live tab between television and radio. */
    fun showLive(radio: Boolean) {
        getSharedPreferences("prism", MODE_PRIVATE).edit().putBoolean("liveRadio", radio).apply()
        show(R.id.navLive)
    }

    private fun showTitle(tab: Int) {
        findViewById<MaterialToolbar>(R.id.toolbar).title = if (tab == R.id.navHome) "StreamQube"
            else findViewById<BottomNavigationView>(R.id.nav).menu.findItem(tab).title
    }

    override fun onResume() {
        super.onResume()
        val tab = findViewById<BottomNavigationView>(R.id.nav).selectedItemId
        homeFirst.isEnabled = tab != R.id.navHome
        showTitle(tab)
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val pending = MediaController.Builder(this, token).buildAsync()
        future = pending
        pending.addListener({
            if (future !== pending || pending.isCancelled) return@addListener
            player = runCatching { pending.get() }.getOrNull()
            player?.addListener(listener)
            showMini()
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStop() {
        super.onStop()
        player?.removeListener(listener)
        player = null
        future?.let(MediaController::releaseFuture)
        future = null
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) (supportFragmentManager.findFragmentById(R.id.content) as? DownloadsFragment)?.fillFromClipboard()
    }

    private var selecting = false

    /** While items are selected, the top bar tells how many and the tabs make way for what can be done with them. */
    fun showSelection(count: Int, actions: List<BarAction>, close: () -> Unit, all: () -> Unit) {
        selecting = true
        findViewById<TextView>(R.id.selectTitle).text = "$count selected"
        findViewById<View>(R.id.selectClose).setOnClickListener { close() }
        findViewById<View>(R.id.selectAll).setOnClickListener { all() }
        fillSelectBar(findViewById(R.id.selectBar), actions)
        showBars()
    }

    fun hideSelection() {
        selecting = false
        showBars()
    }

    private fun showBars() {
        listOf(R.id.header, R.id.nav).forEach { findViewById<View>(it).visibility = if (selecting) View.GONE else View.VISIBLE }
        listOf(R.id.selectTop, R.id.selectBar).forEach { findViewById<View>(it).visibility = if (selecting) View.VISIBLE else View.GONE }
        showMini()
    }

    private fun showMini() {
        val p = player
        val playing = p != null && p.mediaItemCount > 0
        findViewById<View>(R.id.mini).visibility = if (playing && !selecting) View.VISIBLE else View.GONE
        if (p == null || !playing) return
        findViewById<TextView>(R.id.miniTitle).text = p.currentMediaItem?.mediaMetadata?.title
        findViewById<ImageButton>(R.id.miniPlay).setImageResource(if (p.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
    }
}
