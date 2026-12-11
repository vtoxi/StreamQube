package com.vtoxi.streamqube

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Favourites, playlists, history, resume points, channel health and settings, as one JSON file.
 * Sign-ins and the vault PIN are left out on purpose: they should not travel in a file.
 */
object Backup {
    private val STORES = listOf("prism", "streams", "health", "resume")
    private const val VERSION = 1

    fun export(context: Context): String {
        val root = JSONObject().put("app", "StreamQube").put("version", VERSION)
        val stores = JSONObject()
        STORES.forEach { name ->
            val values = JSONObject()
            context.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (key, value) ->
                val entry = when (value) {
                    is Boolean -> JSONObject().put("t", "b").put("v", value)
                    is Int -> JSONObject().put("t", "i").put("v", value)
                    is Long -> JSONObject().put("t", "l").put("v", value)
                    is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
                    is String -> JSONObject().put("t", "s").put("v", value)
                    is Set<*> -> JSONObject().put("t", "set").put("v", JSONArray(value.map { it.toString() }))
                    else -> null
                }
                if (entry != null) values.put(key, entry)
            }
            stores.put(name, values)
        }
        return root.put("stores", stores).toString(1)
    }

    /** Replaces the current lists and settings with the file's. Returns how many values were restored. */
    fun import(context: Context, text: String): Int {
        val root = JSONObject(text)
        require(root.optString("app") == "StreamQube") { "This is not a StreamQube backup" }
        val stores = root.getJSONObject("stores")
        var count = 0
        STORES.filter { stores.has(it) }.forEach { name ->
            val values = stores.getJSONObject(name)
            val editor = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            values.keys().forEach { key ->
                val entry = values.getJSONObject(key)
                when (entry.getString("t")) {
                    "b" -> editor.putBoolean(key, entry.getBoolean("v"))
                    "i" -> editor.putInt(key, entry.getInt("v"))
                    "l" -> editor.putLong(key, entry.getLong("v"))
                    "f" -> editor.putFloat(key, entry.getDouble("v").toFloat())
                    "s" -> editor.putString(key, entry.getString("v"))
                    "set" -> {
                        val array = entry.getJSONArray("v")
                        editor.putStringSet(key, (0 until array.length()).map { array.getString(it) }.toSet())
                    }
                }
                count++
            }
            editor.commit()
        }
        return count
    }
}
