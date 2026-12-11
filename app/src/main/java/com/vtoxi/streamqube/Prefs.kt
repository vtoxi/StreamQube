package com.vtoxi.streamqube

import android.content.Context
import com.google.android.material.chip.ChipGroup
import org.json.JSONArray
import org.json.JSONObject

private fun prefs(context: Context) = context.getSharedPreferences("prism", Context.MODE_PRIVATE)

// 0 means the best the site offers
private val QUALITY_CHIPS = mapOf(
    R.id.qBest to 0, R.id.q1440 to 1440, R.id.q1080 to 1080, R.id.q720 to 720, R.id.q360 to 360
)

fun savedQuality(context: Context): Int = prefs(context).getInt("quality", 1080)

/** Shows the remembered video quality on the chips and remembers a new pick. */
fun bindQuality(group: ChipGroup) {
    val context = group.context
    val saved = savedQuality(context)
    QUALITY_CHIPS.entries.firstOrNull { it.value == saved }?.let { group.check(it.key) }
    group.setOnCheckedStateChangeListener { _, ids ->
        QUALITY_CHIPS[ids.firstOrNull()]?.let { prefs(context).edit().putInt("quality", it).apply() }
    }
}

data class Failure(val url: String, val audio: Boolean, val quality: Int, val error: String)

/** The last 30 failed downloads, kept so they can be retried. */
object Failures {
    @Synchronized
    fun list(context: Context): List<Failure> {
        val array = JSONArray(prefs(context).getString("failures", "[]"))
        return List(array.length()) {
            val item = array.getJSONObject(it)
            Failure(item.getString("url"), item.getBoolean("audio"), item.getInt("quality"), item.getString("error"))
        }
    }

    @Synchronized
    fun add(context: Context, failure: Failure) = save(context, listOf(failure) + list(context).filter { it.url != failure.url })

    @Synchronized
    fun remove(context: Context, url: String) = save(context, list(context).filter { it.url != url })

    @Synchronized
    fun clear(context: Context) = save(context, emptyList())

    private fun save(context: Context, failures: List<Failure>) {
        val array = JSONArray()
        failures.take(30).forEach {
            array.put(JSONObject().put("url", it.url).put("audio", it.audio).put("quality", it.quality).put("error", it.error))
        }
        prefs(context).edit().putString("failures", array.toString()).apply()
    }
}

/** Download and engine choices made in Settings. */
object Options {
    val AUDIO_FORMATS = listOf("mp3", "m4a", "opus")

    fun parallel(context: Context): Int = prefs(context).getInt("parallel", 2).coerceIn(1, 4)
    fun audioFormat(context: Context): String = prefs(context).getString("audioFormat", "mp3")!!.takeIf { it in AUDIO_FORMATS } ?: "mp3"
    fun playlists(context: Context): Boolean = prefs(context).getBoolean("playlists", false)
    fun subtitles(context: Context): Boolean = prefs(context).getBoolean("subtitles", false)
    fun sponsorBlock(context: Context): Boolean = prefs(context).getBoolean("sponsorblock", false)
    fun wifiOnly(context: Context): Boolean = prefs(context).getBoolean("wifiOnly", false)
    fun autoUpdate(context: Context): Boolean = prefs(context).getBoolean("autoUpdate", ENGINE_UPDATES_BY_DEFAULT)

    fun set(context: Context, key: String, value: Any) {
        val editor = prefs(context).edit()
        when (value) {
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            else -> editor.putString(key, value.toString())
        }
        editor.apply()
    }

    fun getBoolean(context: Context, key: String, default: Boolean) = prefs(context).getBoolean(key, default)
    fun getLong(context: Context, key: String) = prefs(context).getLong(key, 0)
}

fun qualityLabel(quality: Int) = if (quality == 0) "Best" else "${quality}p"
