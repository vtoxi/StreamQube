package com.vtoxi.streamqube

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.util.LruCache
import android.util.Size
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.io.RandomAccessFile

val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "3gp", "avi", "mov", "m4v", "ts", "flv", "wmv", "mpg", "mpeg")
val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "amr", "wma")
val IMAGE_EXTENSIONS_ALL = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
val DOCUMENT_EXTENSIONS = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "rtf", "odt", "epub")
val ARCHIVE_EXTENSIONS = setOf("zip", "rar", "7z", "tar", "gz", "apk", "xapk")

enum class Kind { FOLDER, VIDEO, AUDIO, IMAGE, DOCUMENT, ARCHIVE, OTHER }

fun kindOf(file: File): Kind = if (file.isDirectory) Kind.FOLDER else kindOf(file.name)

fun kindOf(name: String): Kind = when (name.substringAfterLast('.', "").lowercase()) {
    in VIDEO_EXTENSIONS -> Kind.VIDEO
    in AUDIO_EXTENSIONS -> Kind.AUDIO
    in IMAGE_EXTENSIONS_ALL -> Kind.IMAGE
    in DOCUMENT_EXTENSIONS -> Kind.DOCUMENT
    in ARCHIVE_EXTENSIONS -> Kind.ARCHIVE
    else -> Kind.OTHER
}

fun kindIcon(kind: Kind): Int = when (kind) {
    Kind.FOLDER -> R.drawable.ic_folder
    Kind.VIDEO -> R.drawable.ic_play
    Kind.AUDIO -> R.drawable.ic_music
    Kind.IMAGE -> R.drawable.ic_image
    Kind.ARCHIVE -> R.drawable.ic_download
    else -> R.drawable.ic_stream
}

fun mimeOf(name: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "*/*"

/** Whether a file without a known extension is really a video, judged by its first bytes. */
fun sniffVideo(file: File): Boolean = runCatching {
    RandomAccessFile(file, "r").use { input ->
        val head = ByteArray(12)
        if (input.read(head) < 12) return false
        // MP4/MOV/3GP: "ftyp" at offset 4; Matroska/WebM: EBML magic; FLV; MPEG-TS sync byte
        String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp" ||
            (head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() && head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte()) ||
            String(head, 0, 3, Charsets.ISO_8859_1) == "FLV" ||
            (head[0] == 0x47.toByte() && file.length() > 188 * 4 && run {
                input.seek(188)
                input.read() == 0x47
            })
    }
}.getOrDefault(false)

/** All-files access: needed to browse every folder, hide files and find other apps' videos. */
object Storage {
    val root: File get() = Environment.getExternalStorageDirectory()

    fun hasAccess(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun requestAccess(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 30) {
            val own = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${activity.packageName}"))
            runCatching { activity.startActivity(own) }
                .onFailure { activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        } else {
            activity.requestPermissions(
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 41
            )
        }
    }

    /** A content:// address other apps may open, for sharing and "Open with". */
    fun shareUri(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    /** Tells the gallery and other apps about added, moved or removed files. */
    fun rescan(context: Context, vararg paths: String) {
        if (paths.isEmpty()) return
        MediaScannerConnection.scanFile(context.applicationContext, paths, null, null)
    }

    /** Lists a file and everything inside it, for rescanning after a folder changes. */
    fun allPaths(file: File): List<String> =
        if (file.isDirectory) file.walkTopDown().maxDepth(8).map { it.absolutePath }.toList() else listOf(file.absolutePath)

    /** Free name in [folder]: "name (2).ext" when "name.ext" is taken. */
    fun freeName(folder: File, name: String): File {
        var target = File(folder, name)
        val base = name.substringBeforeLast('.')
        val extension = if ('.' in name && !name.startsWith('.')) "." + name.substringAfterLast('.') else ""
        var n = 2
        while (target.exists()) target = File(folder, "$base (${n++})$extension")
        return target
    }

    /** Moves by renaming when possible (same storage, instant), otherwise copies then deletes. */
    fun move(source: File, folder: File, progress: (String) -> Unit = {}): File {
        val target = freeName(folder, source.name)
        if (source.renameTo(target)) return target
        copy(source, folder, progress, target)
        check(source.deleteRecursively()) { "Copied, but ${source.name} could not be removed" }
        return target
    }

    fun copy(source: File, folder: File, progress: (String) -> Unit = {}, into: File? = null): File {
        val target = into ?: freeName(folder, source.name)
        check(!target.absolutePath.startsWith(source.absolutePath + "/")) { "Cannot copy a folder into itself" }
        if (source.isDirectory) {
            target.mkdirs()
            source.listFiles().orEmpty().forEach { copy(it, target, progress) }
        } else {
            progress(source.name)
            source.copyTo(target, overwrite = false)
        }
        return target
    }

    fun folderSize(file: File): Long =
        if (file.isFile) file.length() else file.walkTopDown().maxDepth(30).filter { it.isFile }.sumOf { it.length() }

    private val thumbnails = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()) {
        // counted in kilobytes: grid tiles are many times larger than list icons
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount / 1024 + 1
    }

    /** Thumbnail of a video, image or song with artwork; null when there is none. Call off the main thread. */
    fun thumbnail(file: File, side: Int, kind: Kind = kindOf(file)): Bitmap? {
        val key = "${file.absolutePath}:${file.lastModified()}:$side"
        thumbnails.get(key)?.let { return it }
        val size = Size(side, side)
        val bitmap = runCatching {
            when (kind) {
                Kind.VIDEO -> ThumbnailUtils.createVideoThumbnail(file, size, null)
                Kind.IMAGE -> ThumbnailUtils.createImageThumbnail(file, size, null)
                Kind.AUDIO -> ThumbnailUtils.createAudioThumbnail(file, size, null)
                else -> null
            }
        }.getOrNull() ?: return null
        thumbnails.put(key, bitmap)
        return bitmap
    }

    fun cachedThumbnail(file: File, side: Int): Bitmap? = thumbnails.get("${file.absolutePath}:${file.lastModified()}:$side")

    /** Path of a file StreamQube saved, from its MediaStore folder and name. */
    fun fileFor(relativePath: String, name: String): File = File(root, relativePath.trimEnd('/') + "/" + name)
}
