package com.vtoxi.streamqube

import android.content.Context
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import java.io.File

class LoginActivity : AppCompatActivity() {
    private var web: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val site = intent.getStringExtra("site")
        val start = SITES[site] ?: return finish()
        setContentView(R.layout.activity_login)
        findViewById<MaterialToolbar>(R.id.toolbar).apply {
            title = site
            setNavigationOnClickListener { finish() }
        }
        web = findViewById<WebView>(R.id.web).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                // sites try to jump to their own app (vk://, intent://), which a WebView cannot load
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    request.url.scheme !in listOf("https", "http")

                override fun onPageFinished(view: WebView, url: String) = export(this@LoginActivity)
            }
            loadUrl(start)
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web?.canGoBack() == true) web?.goBack() else finish()
            }
        })
    }

    override fun onPause() {
        super.onPause()
        export(this)
    }

    companion object {
        val SITES = linkedMapOf(
            "Instagram" to "https://www.instagram.com/accounts/login/",
            "Facebook" to "https://m.facebook.com/login/",
            "TikTok" to "https://www.tiktok.com/login",
            "X" to "https://x.com/login",
            "VK" to "https://m.vk.ru/",
            "Reddit" to "https://www.reddit.com/login",
            "Pinterest" to "https://www.pinterest.com/login/",
            "Vimeo" to "https://vimeo.com/log_in",
            "Twitch" to "https://www.twitch.tv/login",
            "LinkedIn" to "https://www.linkedin.com/login",
        )

        /** Writes the WebView session cookies to private storage for yt-dlp. */
        fun export(context: Context) {
            val body = SITES.values.joinToString("") { url ->
                val domain = url.substringAfter("//").substringBefore('/').removePrefix("www.").removePrefix("m.")
                CookieManager.getInstance().getCookie(url)?.let {
                    // VK serves vk.ru, while links and yt-dlp also use vk.com
                    netscapeCookies(domain, it) + if (domain == "vk.ru") netscapeCookies("vk.com", it) else ""
                }.orEmpty()
            }
            File(context.filesDir, "cookies.txt").writeText("# Netscape HTTP Cookie File\n$body")
        }

        fun connected(context: Context): List<String> =
            File(context.filesDir, "cookies.txt").let { if (it.exists()) signedIn(it.readText()) else emptyList() }

        /** CookieManager cannot delete by site, so each of the site's cookies is expired by name. */
        fun signOut(context: Context, site: String) {
            val url = SITES[site] ?: return
            val domain = url.substringAfter("//").substringBefore('/').removePrefix("www.").removePrefix("m.")
            val cookies = CookieManager.getInstance()
            cookies.getCookie(url)?.split(';')?.forEach {
                val expired = "${it.substringBefore('=').trim()}=; Max-Age=0; Path=/; Secure"
                cookies.setCookie(url, expired)
                cookies.setCookie(url, "$expired; Domain=.$domain")
            }
            cookies.flush()
            export(context)
        }

        fun signOut(context: Context) {
            CookieManager.getInstance().removeAllCookies(null)
            File(context.filesDir, "cookies.txt").delete()
        }
    }
}
