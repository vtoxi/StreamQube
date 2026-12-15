package com.vtoxi.streamqube

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.net.URLEncoder

/** Sites on the start page, in order. */
val BROWSER_SITES = linkedMapOf(
    "YouTube" to "https://m.youtube.com/",
    "Instagram" to "https://www.instagram.com/",
    "TikTok" to "https://www.tiktok.com/",
    "Facebook" to "https://m.facebook.com/watch/",
    "X" to "https://x.com/",
    "LinkedIn" to "https://www.linkedin.com/feed/",
    "Reddit" to "https://www.reddit.com/",
    "Vimeo" to "https://vimeo.com/watch",
    "Dailymotion" to "https://www.dailymotion.com/",
    "Pinterest" to "https://www.pinterest.com/",
    "Twitch" to "https://m.twitch.tv/",
    "SoundCloud" to "https://m.soundcloud.com/",
)

private val VIDEO_PAGE = listOf(
    Regex("""youtube\.com/(watch|shorts/|live/)"""), Regex("""youtu\.be/."""),
    Regex("""instagram\.com/(p|reel|reels|tv|stories)/"""), Regex("""tiktok\.com/.*/(video|photo)/"""),
    Regex("""facebook\.com/(watch|reel|.*/videos/|share/)"""), Regex("""fb\.watch/"""),
    Regex("""(x|twitter)\.com/.+/status/"""), Regex("""reddit\.com/r/.+/comments/"""),
    Regex("""vimeo\.com/\d+"""), Regex("""dailymotion\.com/video/"""), Regex("""pinterest\.[a-z.]+/pin/"""),
    Regex("""twitch\.tv/(videos/|.+/clip/)"""), Regex("""clips\.twitch\.tv/"""),
    Regex("""linkedin\.com/(posts/|feed/update/|pulse/)"""), Regex("""archive\.org/details/(?!movies/?(\?|$))[^/?#]+"""), Regex("""lnkd\.in/."""), Regex("""soundcloud\.com/[^/]+/[^/?]+"""),
)

/** True for a page that is one video or post, which yt-dlp saves directly. */
fun isVideoPage(url: String): Boolean = VIDEO_PAGE.any { it.containsMatchIn(url) }

private val MEDIA_FILE =Regex("""(?i)\.(mp4|m3u8|webm|mov|m4v|mp3|m4a)(\?|$)""")

/** Common ad and tracking servers, blocked by the browser's ad blocker (and their subdomains). */
private val AD_HOSTS = setOf(
    "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com", "googletagservices.com",
    "google-analytics.com", "googletagmanager.com", "adnxs.com", "adsrvr.org", "amazon-adsystem.com", "criteo.com",
    "criteo.net", "taboola.com", "outbrain.com", "pubmatic.com", "rubiconproject.com", "openx.net", "casalemedia.com",
    "scorecardresearch.com", "moatads.com", "adform.net", "smartadserver.com", "yieldmo.com", "media.net",
    "popads.net", "propellerads.com", "exoclick.com", "adsterra.com", "onclickads.net", "popcash.net", "hilltopads.net",
    "mgid.com", "revcontent.com", "zedo.com", "adcolony.com", "unityads.unity3d.com", "applovin.com", "inmobi.com",
    "quantserve.com", "bidswitch.net", "3lift.com", "sharethrough.com", "teads.tv", "spotxchange.com", "33across.com",
    "adskeeper.com", "juicyads.com", "trafficjunky.net", "a-ads.com", "coinzilla.io", "bidvertiser.com",
)

/** True for an ad server or any of its subdomains. */
fun isAdHost(host: String): Boolean {
    var h = host.lowercase()
    while (true) {
        if (h in AD_HOSTS) return true
        val dot = h.indexOf('.')
        if (dot < 0 || h.indexOf('.', dot + 1) < 0) return false
        h = h.substring(dot + 1)
    }
}

/** What the address box turns into: an address as typed, or a web search. */
fun browserTarget(input: String): String {
    val text = input.trim()
    return when {
        Regex("""(?i)^https?://\S+$""").matches(text) -> text
        !text.contains(' ') && Regex("""^[\w-]+(\.[\w-]+)+(/\S*)?$""").matches(text) -> "https://$text"
        else -> "https://www.google.com/search?q=" + URLEncoder.encode(text, "UTF-8")
    }
}

/**
 * Browse YouTube and other sites inside StreamQube. The Download button saves the open video without
 * copying links; plain video files the page loads are offered too.
 */
class BrowserActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private val tabs = mutableListOf<WebView>()
    private lateinit var loading: LinearProgressIndicator
    private var adBlock = true
    private lateinit var address: EditText
    private lateinit var download: ExtendedFloatingActionButton
    private val found = LinkedHashSet<String>()
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_browser)
        address = findViewById(R.id.address)
        download = findViewById(R.id.download)
        loading = findViewById(R.id.loading)
        adBlock = getSharedPreferences("prism", MODE_PRIVATE).getBoolean("adBlock", true)
        web = newTab()
        address.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_GO) {
                open(browserTarget(address.text.toString()))
                true
            } else false
        }
        findViewById<View>(R.id.close).setOnClickListener { finish() }
        findViewById<View>(R.id.reload).setOnClickListener { web.reload() }
        findViewById<View>(R.id.menu).setOnClickListener { showMenu(it) }
        download.setOnClickListener { offerDownload() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullscreenView != null -> exitFullscreen()
                    web.canGoBack() -> web.goBack()
                    else -> finish()
                }
            }
        })
        val start = intent.dataString ?: intent.getStringExtra("url")
        when {
            savedInstanceState != null -> web.restoreState(savedInstanceState)
            start != null -> open(start)
            else -> showStartPage()
        }
    }

    /** A new tab, shown at once. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun newTab(): WebView {
        val view = WebView(this)
        findViewById<FrameLayout>(R.id.webs).addView(view, FrameLayout.LayoutParams(-1, -1))
        tabs += view
        tabs.forEach { it.visibility = if (it === view) View.VISIBLE else View.GONE }
        // WebView keeps cookies, session ones included, on disk: sign-ins last until "Sign out of all sites"
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        // lets Google Password Manager (or any autofill service) save and fill sign-ins
        view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
        view.settings.apply {
            javaScriptEnabled = true
            // "Sign in with ..." buttons open their login in a popup window
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme
                if (scheme == "http" || scheme == "https" || scheme == "about" || scheme == "data") return false
                // intent:// and app links: a WebView cannot open them, so try the matching app instead
                runCatching {
                    val intent = if (scheme == "intent") Intent.parseUri(request.url.toString(), Intent.URI_INTENT_SCHEME)
                    else Intent(Intent.ACTION_VIEW, request.url)
                    intent.fallbackUrl()?.let { view.loadUrl(it); return true }
                }
                return true
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (Uri.parse(url).host == "accounts.google.com") googleHint(url)
                if (view !== web) return
                found.clear()
                showAddress(url)
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (view === web) showAddress(url)
                LoginActivity.export(this@BrowserActivity)
                if (url.startsWith("http")) Saved.add(this@BrowserActivity, "webhistory", Station(view.title?.ifBlank { null } ?: url, url))
            }

            // YouTube and other single-page sites change videos without loading a new page
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                if (view === web) showAddress(url)
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url.toString()
                if (adBlock && isAdHost(request.url.host.orEmpty())) {
                    return WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0)))
                }
                // YouTube streams in pieces that cannot be saved alone; the page link is used instead
                if ((MEDIA_FILE.containsMatchIn(url) && "googlevideo.com" !in url) || "licdn.com/playlist/vid/" in url) {
                    runOnUiThread {
                        if (view === web && found.add(url)) showAddress(view.url.orEmpty())
                    }
                }
                return null
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (view !== web) return
                loading.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                loading.setProgressCompat(newProgress, true)
            }

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message): Boolean {
                val tab = newTab()
                switchTo(tab)
                (resultMsg.obj as WebView.WebViewTransport).webView = tab
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView) = closeTab(window)

            override fun onShowCustomView(view: View, callback: CustomViewCallback) = enterFullscreen(view, callback)
            override fun onHideCustomView() = exitFullscreen()
        }
        return view
    }

    private var googleHinted = false

    /** Google refuses sign-in inside app browsers ("This browser or app may not be secure"). */
    private fun googleHint(url: String) {
        if (googleHinted) return
        googleHinted = true
        MaterialAlertDialogBuilder(this)
            .setTitle("Signing in with Google")
            .setMessage("Google often blocks sign-in inside apps. If it says this browser may not be secure, open the page in Chrome, where your Google account and saved passwords already work. Sites with their own email and password sign-in work here, and saved passwords fill in automatically.")
            .setPositiveButton("Open in Chrome") { _, _ -> runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(web.url ?: url))) } }
            .setNegativeButton("Try here", null)
            .show()
    }

    private fun switchTo(tab: WebView) {
        web.onPause()
        web = tab
        tabs.forEach { it.visibility = if (it === tab) View.VISIBLE else View.GONE }
        tab.onResume()
        found.clear()
        showAddress(tab.url.orEmpty())
    }

    private fun closeTab(tab: WebView) {
        if (tabs.size == 1) return finish()
        val index = tabs.indexOf(tab)
        tabs.remove(tab)
        findViewById<FrameLayout>(R.id.webs).removeView(tab)
        if (tab === web) switchTo(tabs[(index - 1).coerceAtLeast(0)])
        tab.destroy()
        CookieManager.getInstance().flush()
    }

    private fun showTabs() {
        val labels = tabs.map { (if (it === web) "● " else "") + (it.title?.ifBlank { null } ?: it.url ?: "Start page") } + "+ New tab"
        MaterialAlertDialogBuilder(this)
            .setTitle("Tabs (${tabs.size})")
            .setItems(labels.toTypedArray()) { _, i ->
                if (i == tabs.size) {
                    val tab = newTab()
                    switchTo(tab)
                    showStartPage()
                } else switchTo(tabs[i])
            }
            .setNeutralButton("Close this tab") { _, _ -> closeTab(web) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Saved pages (bookmarks) or recent pages (history), newest first. */
    private fun showSaved(key: String, title: String) {
        val pages = Saved.list(this, key).take(150)
        if (pages.isEmpty()) return Toast.makeText(this, "Nothing here yet", Toast.LENGTH_SHORT).show()
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setItems(pages.map { it.name }.toTypedArray()) { _, i -> open(pages[i].url) }
            .setNeutralButton(if (key == "bookmarks") "Remove this page" else "Clear history") { _, _ ->
                if (key == "bookmarks") web.url?.let { Saved.remove(this, key, it) }
                else getSharedPreferences("streams", MODE_PRIVATE).edit().remove(key).apply()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onPause() {
        super.onPause()
        web.onPause()
        LoginActivity.export(this)
        CookieManager.getInstance().flush()
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
    }

    override fun onStop() {
        super.onStop()
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        tabs.forEach { it.destroy() }
        CookieManager.getInstance().flush()
        super.onDestroy()
    }

    private fun open(url: String) {
        hideKeyboard()
        web.loadUrl(url)
    }

    private fun showAddress(url: String) {
        if (!address.hasFocus()) address.setText(if (url.startsWith("data:") || url == "about:blank") "" else url)
        val page = isVideoPage(url)
        // films on commercial free-streaming sites are for watching there, not saving
        download.visibility = if (!isWatchOnly(url) && (page || found.isNotEmpty() || isLinkedIn(url))) View.VISIBLE else View.GONE
        download.text = if (!page && found.isNotEmpty()) "Videos found (${found.size})" else "Download"
    }

    /** The open video, plus any video files the page played, to save or to watch in the player. */
    private fun offerDownload() {
        val url = web.url.orEmpty()
        val choices = mutableListOf<Pair<String, () -> Unit>>()
        if (isLinkedIn(url)) choices += "Save photos on this page" to { saveLinkedInPhotos() }
        if (isVideoPage(url) || (found.isEmpty() && !isLinkedIn(url))) {
            choices += "Download this video" to { grab(url) }
            choices += "Watch in StreamQube player" to {
                web.onPause()
                Streamer.watch(this, url)
            }
        }
        found.toList().takeLast(8).reversed().forEach { media ->
            val name = Uri.parse(media).lastPathSegment.orEmpty().take(50)
            choices += "Download file: $name" to { grab(media) }
            choices += "Play file: $name" to { PlayQueue.play(this, listOf(Uri.parse(media) to name), 0) }
        }
        if (choices.size == 1) return choices[0].second()
        MaterialAlertDialogBuilder(this)
            .setTitle("Save from this page")
            .setItems(choices.map { it.first }.toTypedArray()) { _, i -> choices[i].second() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Queues every post photo the open LinkedIn page shows, the largest copy of each. */
    private fun saveLinkedInPhotos() {
        val script = "(function(){var a=[];document.querySelectorAll('img').forEach(function(i){" +
            "var s=i.currentSrc||i.src;if(s&&s.indexOf('feedshare')>0)a.push(s);});" +
            "return '<x>'+a.map(function(s){return '\"'+s+'\"';}).join(' ')+'</x>';})()"
        web.evaluateJavascript(script) { result ->
            val images = linkedInPost(result.replace("\\u003C", "<").replace("\\\"", "\"")).images
            if (images.isEmpty()) {
                Toast.makeText(this, "No post photos on screen. Scroll to a post with photos, or open the post.", Toast.LENGTH_LONG).show()
                return@evaluateJavascript
            }
            images.forEach { DownloadService.start(this, it, false, savedQuality(this)) }
            Toast.makeText(this, "Saving ${images.size} photo${if (images.size == 1) "" else "s"} to Photos", Toast.LENGTH_SHORT).show()
        }
    }

    /** Opens the usual quality and audio sheet for this link. */
    private fun grab(url: String) {
        startActivity(
            Intent(this, GrabActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, url)
        )
    }

    private fun showMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            val tabsItem = menu.add("Tabs (${tabs.size})")
            val newTab = menu.add("New tab")
            val bookmark = menu.add("Bookmark this page")
            val bookmarks = menu.add("Bookmarks")
            val history = menu.add("History")
            val blocker = menu.add("Block ads").setCheckable(true).setChecked(adBlock)
            val home = menu.add("Start page")
            val follow = menu.add("Follow this channel")
            val copy = menu.add("Copy link")
            val external = menu.add("Open in another browser")
            val desktop = menu.add("Desktop site").setCheckable(true)
                .setChecked(web.settings.userAgentString?.contains("X11") == true)
            val signOut = menu.add("Sign out of all sites")
            setOnMenuItemClickListener {
                when (it) {
                    tabsItem -> showTabs()
                    newTab -> {
                        switchTo(newTab())
                        showStartPage()
                    }
                    bookmark -> web.url?.takeIf { it.startsWith("http") }?.let { url ->
                        Saved.add(this@BrowserActivity, "bookmarks", Station(web.title?.ifBlank { null } ?: url, url))
                        Toast.makeText(this@BrowserActivity, "Bookmarked", Toast.LENGTH_SHORT).show()
                    }
                    bookmarks -> showSaved("bookmarks", "Bookmarks")
                    history -> showSaved("webhistory", "History")
                    blocker -> {
                        adBlock = !adBlock
                        getSharedPreferences("prism", MODE_PRIVATE).edit().putBoolean("adBlock", adBlock).apply()
                        web.reload()
                    }
                    home -> showStartPage()
                    follow -> web.url?.takeIf { it.startsWith("http") }?.let { url ->
                        FollowingActivity.follow(this@BrowserActivity, url, web.title?.ifBlank { null } ?: url)
                    }
                    copy -> {
                        getSystemService(android.content.ClipboardManager::class.java)
                            .setPrimaryClip(android.content.ClipData.newPlainText("link", web.url))
                        Toast.makeText(this@BrowserActivity, "Link copied", Toast.LENGTH_SHORT).show()
                    }
                    signOut -> MaterialAlertDialogBuilder(this@BrowserActivity)
                        .setTitle("Sign out of all sites?")
                        .setMessage("Clears every login, cookie and saved site data in this browser. Saved passwords in your autofill service stay.")
                        .setPositiveButton("Sign out") { _, _ ->
                            LoginActivity.signOut(this@BrowserActivity)
                            android.webkit.WebStorage.getInstance().deleteAllData()
                            CookieManager.getInstance().flush()
                            web.reload()
                            Toast.makeText(this@BrowserActivity, "Signed out of all sites", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                    external -> runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(web.url))) }
                    desktop -> {
                        web.settings.userAgentString = if (it.isChecked) null
                        else "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
                        web.reload()
                    }
                }
                true
            }
            show()
        }
    }

    private fun showStartPage() {
        val dark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val (bg, fg, tile) = if (dark) Triple("#121212", "#eeeeee", "#262626") else Triple("#fafafa", "#222222", "#ececec")
        val tiles = BROWSER_SITES.entries.joinToString("") { (name, url) ->
            "<a href=\"$url\"><b>${name.first()}</b><span>$name</span></a>"
        }
        val html = """<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>body{background:$bg;color:$fg;font-family:sans-serif;margin:0;padding:24px 16px}
            h2{font-weight:500;margin:8px 4px 20px}p{opacity:.7;margin:4px 4px 20px;font-size:14px}
            .g{display:grid;grid-template-columns:repeat(4,1fr);gap:12px}
            a{display:flex;flex-direction:column;align-items:center;text-decoration:none;color:$fg;font-size:12px}
            b{display:flex;width:56px;height:56px;border-radius:18px;background:$tile;align-items:center;justify-content:center;font-size:22px;margin-bottom:6px}
            </style></head><body><h2>Browse and download</h2>
            <p>Open a video, then tap Download. No copying links.</p><div class="g">$tiles</div></body></html>"""
        web.loadDataWithBaseURL("https://streamqube.local/", html, "text/html", "UTF-8", null)
        address.setText("")
    }

    private fun enterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        fullscreenView?.let { exitFullscreen() }
        fullscreenView = view
        fullscreenCallback = callback
        findViewById<FrameLayout>(R.id.fullscreen).apply {
            addView(view, FrameLayout.LayoutParams(-1, -1))
            visibility = View.VISIBLE
        }
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun exitFullscreen() {
        val view = fullscreenView ?: return
        findViewById<FrameLayout>(R.id.fullscreen).apply {
            removeView(view)
            visibility = View.GONE
        }
        fullscreenView = null
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
    }

    private fun hideKeyboard() {
        address.clearFocus()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(address.windowToken, 0)
    }

    private fun Intent.fallbackUrl(): String? = getStringExtra("browser_fallback_url")?.takeIf { it.startsWith("http") }

    companion object {
        fun open(context: Context, url: String? = null) =
            context.startActivity(Intent(context, BrowserActivity::class.java).putExtra("url", url))
    }
}
