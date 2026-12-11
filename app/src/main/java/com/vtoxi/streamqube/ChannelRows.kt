package com.vtoxi.streamqube

import android.content.res.ColorStateList
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.view.LayoutInflater
import coil.dispose
import coil.load

/** One channel, station or file line: logo, favourite star and working/not-working dot. */
fun bindStation(
    view: View, station: Station, icon: Int, favourite: Boolean?, health: Boolean?, onStar: (() -> Unit)? = null
) {
    view.findViewById<TextView>(R.id.title).text = station.name
    view.findViewById<TextView>(R.id.subtitle).text = station.details.ifEmpty { station.url }
    view.findViewById<ImageView>(R.id.icon).apply {
        val side = (40 * resources.displayMetrics.density).toInt()
        layoutParams = layoutParams.apply { width = side; height = side }
        dispose()
        if (station.logo.startsWith("http")) {
            scaleType = ImageView.ScaleType.FIT_CENTER
            load(station.logo) {
                placeholder(icon)
                error(icon)
            }
        } else {
            scaleType = ImageView.ScaleType.CENTER
            setImageResource(icon)
        }
    }
    view.findViewById<ImageButton>(R.id.star).apply {
        visibility = if (favourite == null) View.GONE else View.VISIBLE
        setImageResource(if (favourite == true) R.drawable.ic_star_on else R.drawable.ic_star_off)
        contentDescription = if (favourite == true) "Remove from favourites" else "Add to favourites"
        setOnClickListener { onStar?.invoke() }
    }
    view.findViewById<View>(R.id.dot).apply {
        visibility = if (health == null) View.GONE else View.VISIBLE
        backgroundTintList = ColorStateList.valueOf(if (health == false) 0xFFEF4444.toInt() else 0xFF22C55E.toInt())
        contentDescription = if (health == false) "Not working" else "Working"
    }
}

fun stationRow(parent: ViewGroup): View = LayoutInflater.from(parent.context).inflate(R.layout.row, parent, false)
