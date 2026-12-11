package com.vtoxi.streamqube

import android.content.Context
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** A pick-one list with a search box, for lists too long to scroll through. */
fun searchPick(context: Context, title: String, labels: List<String>, onPick: (Int) -> Unit) {
    val margin = (20 * context.resources.displayMetrics.density).toInt()
    var shown = labels.indices.toList()
    val adapter = ArrayAdapter(context, android.R.layout.simple_list_item_1, labels.toMutableList())
    val search = EditText(context).apply {
        hint = "Search"
        isSingleLine = true
    }
    val list = ListView(context).apply { this.adapter = adapter }
    val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(margin, 0, margin, 0)
        addView(search)
        addView(list)
    }
    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(title)
        .setView(content)
        .setNegativeButton("Cancel", null)
        .create()
    search.doAfterTextChanged { text ->
        shown = labels.indices.filter { labels[it].contains(text.toString().trim(), ignoreCase = true) }
        adapter.clear()
        adapter.addAll(shown.map { labels[it] })
    }
    list.setOnItemClickListener { _, _, position, _ ->
        dialog.dismiss()
        onPick(shown[position])
    }
    dialog.show()
}
