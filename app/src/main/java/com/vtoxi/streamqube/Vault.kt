package com.vtoxi.streamqube

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

/** One hidden file: where it came from and where it sits now. */
data class Hidden(val id: String, val name: String, val from: String, val size: Long, val hiddenAt: Long) {
    val kind get() = kindOf(name)
}

/**
 * Hidden, PIN-locked files. They move into a hidden folder on the phone's storage, renamed so that no
 * gallery or player lists them, and only StreamQube shows them after the PIN. Moving is a rename, so
 * even large videos hide instantly, and the files survive reinstalling the app. They are not encrypted.
 */
object Vault {
    private fun prefs(context: Context) = context.getSharedPreferences("vault", Context.MODE_PRIVATE)

    val folder: File get() = File(Storage.root, ".StreamQubeVault")
    private val index: File get() = File(folder, ".index.json")

    // region PIN

    fun hasPin(context: Context) = prefs(context).contains("pin")

    fun setPin(context: Context, pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }.toHex()
        prefs(context).edit().putString("salt", salt).putString("pin", hash(salt, pin)).apply()
    }

    fun checkPin(context: Context, pin: String): Boolean {
        val prefs = prefs(context)
        val salt = prefs.getString("salt", null) ?: return false
        return MessageDigest.isEqual(hash(salt, pin).toByteArray(), prefs.getString("pin", "")!!.toByteArray())
    }

    fun useFingerprint(context: Context) = prefs(context).getBoolean("fingerprint", true)
    fun setUseFingerprint(context: Context, on: Boolean) = prefs(context).edit().putBoolean("fingerprint", on).apply()

    private fun hash(salt: String, pin: String): String =
        MessageDigest.getInstance("SHA-256").digest("$salt:$pin".toByteArray()).toHex()

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    // endregion

    @Synchronized
    fun list(): List<Hidden> {
        if (!index.exists()) return emptyList()
        val array = runCatching { JSONArray(index.readText()) }.getOrDefault(JSONArray())
        return List(array.length()) {
            val o = array.getJSONObject(it)
            Hidden(o.getString("id"), o.getString("name"), o.getString("from"), o.optLong("size"), o.optLong("hiddenAt"))
        }.filter { fileOf(it).exists() }
    }

    @Synchronized
    private fun save(items: List<Hidden>) {
        prepare()
        val array = JSONArray()
        items.forEach {
            array.put(JSONObject().put("id", it.id).put("name", it.name).put("from", it.from).put("size", it.size).put("hiddenAt", it.hiddenAt))
        }
        val temp = File(folder, ".index.tmp")
        temp.writeText(array.toString())
        check(temp.renameTo(index) || run { index.delete(); temp.renameTo(index) }) { "Could not save the vault list" }
    }

    private fun prepare() {
        folder.mkdirs()
        File(folder, ".nomedia").apply { if (!exists()) createNewFile() }
    }

    /** The file on storage. Its extension is not a media one, so scanners skip it. */
    fun fileOf(item: Hidden): File = File(folder, item.id + ".sqv")

    /** Moves files in; returns how many were hidden. Call off the main thread. */
    @Synchronized
    fun hide(context: Context, files: List<File>): Int {
        prepare()
        val items = list().toMutableList()
        var count = 0
        for (file in files) {
            if (!file.isFile) continue
            val item = Hidden(UUID.randomUUID().toString(), file.name, file.parent.orEmpty(), file.length(), System.currentTimeMillis())
            val target = fileOf(item)
            val moved = file.renameTo(target) || runCatching {
                file.copyTo(target)
                file.delete()
            }.getOrDefault(false)
            if (!moved) continue
            items += item
            count++
            Storage.rescan(context, file.absolutePath)
        }
        save(items)
        return count
    }

    /** Puts files back where they were, or in Download/StreamQube/Restored if that folder is gone. */
    @Synchronized
    fun restore(context: Context, chosen: List<Hidden>): Int {
        val items = list().toMutableList()
        var count = 0
        for (item in chosen) {
            val folder = File(item.from).takeIf { it.isDirectory || it.mkdirs() }
                ?: File(Storage.root, "Download/StreamQube/Restored").apply { mkdirs() }
            val target = Storage.freeName(folder, item.name)
            val source = fileOf(item)
            val moved = source.renameTo(target) || runCatching { source.copyTo(target); source.delete() }.getOrDefault(false)
            if (!moved) continue
            items.removeAll { it.id == item.id }
            count++
            Storage.rescan(context, target.absolutePath)
        }
        save(items)
        return count
    }

    @Synchronized
    fun delete(chosen: List<Hidden>): Int {
        val ids = chosen.map { it.id }.toSet()
        val count = chosen.count { fileOf(it).delete() }
        save(list().filter { it.id !in ids })
        return count
    }

    @Synchronized
    fun rename(item: Hidden, name: String) =
        save(list().map { if (it.id == item.id) it.copy(name = name) else it })
}
