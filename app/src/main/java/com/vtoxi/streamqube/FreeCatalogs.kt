package com.vtoxi.streamqube

import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors

/** A legal source of free films and shows. Edit this list to add or remove one. */
class Catalog(val name: String, val url: String, val description: String, val badge: String)

val FREE_CATALOGS = listOf(
    Catalog("Internet Archive Movies", "https://archive.org/details/movies", "Public-domain films, classics, silent movies and more", "Download allowed"),
    Catalog("Public Domain Movies", "https://publicdomainmovie.net", "Classic films in the public domain", "Public domain"),
    Catalog("YouTube Movies and TV", "https://www.youtube.com/channel/UCuVPpxrm2VAgpH3Ktln4HXg", "Free movies with ads", "Watch only"),
    Catalog("Tubi", "https://tubitv.com", "Free movies and shows with ads", "Watch only"),
    Catalog("Pluto TV", "https://pluto.tv", "Free live channels and on-demand", "Watch only"),
    Catalog("The Roku Channel", "https://therokuchannel.roku.com", "Free ad-supported movies and TV, mainly US", "Watch only"),
    Catalog("Plex Free", "https://watch.plex.tv", "Free movies and live TV", "Watch only"),
    Catalog("PBS", "https://www.pbs.org/video/", "Documentaries and series", "Watch only"),
    Catalog("Crackle", "https://www.crackle.com", "Free movies and series with ads", "Watch only"),
    Catalog("Vimeo Free Movies", "https://vimeo.com/watch", "Independent films", "Watch only"),
    Catalog("Kanopy", "https://www.kanopy.com", "Free with a library card or university login", "Library card"),
    Catalog("Hoopla", "https://www.hoopladigital.com", "Free with a library card", "Library card"),
)

private fun hostOf(url: String) = url.substringAfter("://").substringBefore('/').substringBefore('?').lowercase().removePrefix("www.")

/** Sites where films are only streamed: the browser offers no download there. YouTube and Vimeo are left out, as their own videos can be saved. */
fun isWatchOnly(url: String): Boolean {
    val host = hostOf(url)
    return FREE_CATALOGS.filter { it.badge != "Download allowed" && it.badge != "Public domain" }.map { hostOf(it.url) }
        .filter { it != "youtube.com" && it != "vimeo.com" }
        .any { host == it || host.endsWith(".$it") }
}

const val FREE_NOTE = "Availability depends on your country. StreamQube only opens these sites; downloads are offered only where the site allows it."

/** One catalogue as a card: a letter tile, its name, what it offers and whether downloading is allowed. */
fun catalogCard(context: Context, catalog: Catalog, compact: Boolean): MaterialCardView {
    val unit = context.resources.displayMetrics.density
    fun px(v: Int) = (v * unit).toInt()
    return MaterialCardView(context).apply {
        radius = px(16).toFloat()
        isClickable = true
        isFocusable = true
        setOnClickListener { BrowserActivity.open(context, catalog.url) }
        addView(LinearLayout(context).apply {
            orientation = if (compact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (compact) Gravity.START else Gravity.CENTER_VERTICAL
            setPadding(px(14), px(14), px(14), px(14))
            addView(TextView(context).apply {
                text = catalog.name.first().toString()
                textSize = 20f
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.thumb_large)
                setTextColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSecondaryContainer, 0))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(px(44), px(44)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(if (compact) 0 else px(14), if (compact) px(10) else 0, 0, 0)
                addView(TextView(context).apply {
                    text = catalog.name
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
                    maxLines = if (compact) 2 else 1
                })
                if (!compact) addView(TextView(context).apply {
                    text = catalog.description
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
                    setTextColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, 0))
                })
                addView(TextView(context).apply {
                    text = catalog.badge
                    textSize = 11f
                    setPadding(px(8), px(2), px(8), px(2))
                    setBackgroundResource(R.drawable.search_pill)
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6) })
            }, LinearLayout.LayoutParams(if (compact) LinearLayout.LayoutParams.MATCH_PARENT else 0, LinearLayout.LayoutParams.WRAP_CONTENT, if (compact) 0f else 1f))
        })
    }
}

/** Legal free films and TV, each opened in StreamQube's browser. */
class FreeCatalogsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val unit = resources.displayMetrics.density
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((12 * unit).toInt(), 0, (12 * unit).toInt(), (24 * unit).toInt()) }
        FREE_CATALOGS.forEach { catalog ->
            list.addView(catalogCard(this, catalog, compact = false), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = (8 * unit).toInt() })
        }
        list.addView(TextView(this).apply {
            text = FREE_NOTE
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            setPadding((4 * unit).toInt(), (8 * unit).toInt(), (4 * unit).toInt(), 0)
        })
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(MaterialToolbar(this@FreeCatalogsActivity).apply {
                title = "Free movies and TV"
                setNavigationIcon(R.drawable.ic_back)
                navigationContentDescription = "Back"
                setNavigationOnClickListener { finish() }
            })
            addView(ScrollView(this@FreeCatalogsActivity).apply { addView(list) })
        })
    }
}
