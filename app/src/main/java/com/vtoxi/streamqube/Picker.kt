package com.vtoxi.streamqube

import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors

/** What the file manager and the vault share: the tile grid, the look of a selected item and the bar of actions. */
const val GRID_COLUMNS = 3

/** Three columns, where [wide] positions take the whole row. A list is the same thing with every row wide. */
fun gridManager(view: RecyclerView, wide: (Int) -> Boolean) = GridLayoutManager(view.context, GRID_COLUMNS).apply {
    spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
        override fun getSpanSize(position: Int) = if (wide(position)) GRID_COLUMNS else 1
    }
}

/** Side of a square tile, less the padding around it. */
fun tileSide(list: RecyclerView): Int = list.width / GRID_COLUMNS - (8 * list.resources.displayMetrics.density).toInt()

/** Whether a folder is mostly pictures, and so reads better as a grid. */
fun mostlyPictures(kinds: List<Kind>): Boolean = kinds.count { it == Kind.VIDEO || it == Kind.IMAGE } * 2 > kinds.size

/** Check badge and tint on a chosen item; a play badge on a video tile. */
fun showPicked(view: View, picked: Boolean, tile: Boolean, kind: Kind) {
    val icon = view.findViewById<ImageView>(R.id.icon)
    icon.foreground = when {
        picked -> ContextCompat.getDrawable(view.context, R.drawable.selected_overlay)
        tile && kind == Kind.VIDEO -> ContextCompat.getDrawable(view.context, R.drawable.play_badge)
        else -> null
    }
    val shade = TypedValue()
    if (picked && !tile) view.setBackgroundColor(MaterialColors.getColor(view, com.google.android.material.R.attr.colorSecondaryContainer))
    else {
        view.context.theme.resolveAttribute(android.R.attr.selectableItemBackground, shade, true)
        view.setBackgroundResource(shade.resourceId)
    }
    // so it is not conveyed by colour alone to screen readers
    ViewCompat.setStateDescription(view, if (picked) "Selected" else null)
}

class BarAction(val label: String, val icon: Int, val run: () -> Unit)

fun fillSelectBar(bar: LinearLayout, actions: List<BarAction>) {
    bar.removeAllViews()
    val unit = bar.resources.displayMetrics.density
    actions.forEach { action ->
        bar.addView(TextView(bar.context).apply {
            text = action.label
            textSize = 12f
            maxLines = 1
            gravity = Gravity.CENTER
            val picture = ContextCompat.getDrawable(context, action.icon)!!.mutate()
            picture.setBounds(0, 0, (24 * unit).toInt(), (24 * unit).toInt())
            setCompoundDrawables(null, picture, null, null)
            compoundDrawablePadding = (4 * unit).toInt()
            setPadding(0, (12 * unit).toInt(), 0, (8 * unit).toInt())
            val ripple = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
            setBackgroundResource(ripple.resourceId)
            isFocusable = true
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = android.widget.Button::class.java.name
                }
            }
            setOnClickListener { action.run() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
    }
}
