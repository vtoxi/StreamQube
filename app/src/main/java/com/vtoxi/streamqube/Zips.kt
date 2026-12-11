package com.vtoxi.streamqube

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** ZIP archives for the file manager. */
object Zips {
    /** Packs files and folders into [target]. Media is stored as is, since it barely shrinks. */
    fun compress(files: List<File>, target: File, progress: (String) -> Unit) {
        ZipOutputStream(target.outputStream().buffered(256 * 1024)).use { zip ->
            files.forEach { top ->
                top.walkTopDown().forEach { file ->
                    val name = top.name + file.path.removePrefix(top.path).replace('\\', '/')
                    if (file.isDirectory) {
                        zip.putNextEntry(ZipEntry("$name/"))
                    } else {
                        progress(file.name)
                        val entry = ZipEntry(name)
                        // media is already compressed, so it gets the fastest level
                        zip.setLevel(if (kindOf(file) in setOf(Kind.VIDEO, Kind.AUDIO, Kind.IMAGE, Kind.ARCHIVE)) 1 else 6)
                        zip.putNextEntry(entry)
                        file.inputStream().use { it.copyTo(zip, 256 * 1024) }
                    }
                    zip.closeEntry()
                }
            }
        }
    }

    /** Unpacks into a new folder beside the archive; entries cannot escape that folder. */
    fun extract(archive: File, progress: (String) -> Unit): File {
        val folder = Storage.freeName(archive.parentFile!!, archive.nameWithoutExtension)
        folder.mkdirs()
        val root = folder.canonicalPath + File.separator
        ZipInputStream(archive.inputStream().buffered(256 * 1024)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val out = File(folder, entry.name).canonicalFile
                check(out.path.startsWith(root) || out.path == folder.canonicalPath) { "Unsafe path in archive: ${entry.name}" }
                if (entry.isDirectory) out.mkdirs() else {
                    progress(out.name)
                    out.parentFile?.mkdirs()
                    out.outputStream().buffered(256 * 1024).use { zip.copyTo(it, 256 * 1024) }
                }
                zip.closeEntry()
            }
        }
        return folder
    }
}
