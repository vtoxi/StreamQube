package com.vtoxi.streamqube

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.OpenableColumns
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import kotlin.concurrent.thread

/** "bytes=100-" or "bytes=100-199" against a file of [size] bytes; null when it does not apply. */
fun parseRange(header: String?, size: Long): LongRange? {
    val match = Regex("""bytes=(\d*)-(\d*)""").find(header ?: return null) ?: return null
    val (a, b) = match.destructured
    if (a.isEmpty() && b.isEmpty()) return null
    val range = if (a.isEmpty()) (size - b.toLong()).coerceAtLeast(0) until size
    else a.toLong()..(b.toLongOrNull()?.coerceAtMost(size - 1) ?: (size - 1))
    return if (range.first in 0 until size && range.last >= range.first) range else null
}

/**
 * A small web server on the phone, reachable from the same Wi-Fi. It lets a Chromecast play files from
 * the phone, and lets a computer's browser download and upload files (Wi-Fi transfer). Every address
 * carries a random key, so other people on the network cannot browse it.
 */
object LanServer {
    private var socket: ServerSocket? = null
    private lateinit var app: Context
    private val shared = HashMap<String, Uri>()
    val key: String = randomKey(8)
    @Volatile var transferOn = false

    private fun randomKey(length: Int): String {
        val letters = "abcdefghjkmnpqrstuvwxyz23456789"
        val random = SecureRandom()
        return (1..length).map { letters[random.nextInt(letters.length)] }.joinToString("")
    }

    /** The phone's address on the local network, if it has one. */
    fun ipAddress(context: Context): String? {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val links = manager.getLinkProperties(manager.activeNetwork) ?: return null
        return links.linkAddresses.map { it.address }.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
    }

    @Synchronized
    fun ensureStarted(context: Context): Int {
        socket?.let { return it.localPort }
        app = context.applicationContext
        val server = (8080..8099).firstNotNullOfOrNull { port -> runCatching { ServerSocket(port) }.getOrNull() }
            ?: ServerSocket(0)
        socket = server
        thread(isDaemon = true, name = "lan-server") {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { handle(client) }; runCatching { client.close() } }
            }
        }
        return server.localPort
    }

    @Synchronized
    fun stopIfIdle() {
        if (transferOn || shared.isNotEmpty()) return
        runCatching { socket?.close() }
        socket = null
    }

    /** An address a Chromecast on the same Wi-Fi can play [uri] from, or null without Wi-Fi. */
    fun castAddress(context: Context, uri: Uri): String? {
        val ip = ipAddress(context) ?: return null
        val port = ensureStarted(context)
        val token = randomKey(12)
        synchronized(shared) { shared[token] = uri }
        return "http://$ip:$port/cast/$token/${Uri.encode(displayName(context, uri))}"
    }

    fun transferAddress(context: Context): String? {
        val ip = ipAddress(context) ?: return null
        return "http://$ip:${ensureStarted(context)}/t/$key/"
    }

    private fun displayName(context: Context, uri: Uri): String = when (uri.scheme) {
        "file" -> File(uri.path.orEmpty()).name
        else -> runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: "media"
    }

    // region HTTP

    private class Request(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: InputStream)

    private fun readRequest(input: BufferedInputStream): Request? {
        fun line(): String? {
            val bytes = java.io.ByteArrayOutputStream()
            while (true) {
                val c = input.read()
                if (c < 0) return if (bytes.size() == 0) null else bytes.toString("UTF-8")
                if (c == '\n'.code) return bytes.toString("UTF-8").trimEnd('\r')
                bytes.write(c)
                if (bytes.size() > 16_384) return null
            }
        }
        val first = line() ?: return null
        val parts = first.split(' ')
        if (parts.size < 2) return null
        val headers = HashMap<String, String>()
        while (true) {
            val header = line() ?: break
            if (header.isEmpty()) break
            val colon = header.indexOf(':')
            if (colon > 0) headers[header.substring(0, colon).trim().lowercase()] = header.substring(colon + 1).trim()
        }
        val target = parts[1]
        val query = target.substringAfter('?', "").split('&').filter { '=' in it }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        return Request(parts[0], URLDecoder.decode(target.substringBefore('?'), "UTF-8"), query, headers, input)
    }

    private fun handle(client: Socket) {
        client.soTimeout = 60_000
        val input = BufferedInputStream(client.getInputStream(), 64 * 1024)
        val output = client.getOutputStream()
        val request = readRequest(input) ?: return
        val segments = request.path.trim('/').split('/')
        when {
            segments.size >= 2 && segments[0] == "cast" -> {
                val uri = synchronized(shared) { shared[segments[1]] } ?: return send(output, 404, "text/plain", "Not found")
                serve(output, request, uri)
            }
            segments.size >= 2 && segments[0] == "t" && segments[1] == key -> {
                if (!transferOn) return send(output, 403, "text/plain", "Wi-Fi transfer is off on the phone")
                transfer(output, request, segments.drop(2).joinToString("/"))
            }
            else -> send(output, 404, "text/plain", "Not found")
        }
    }

    private fun send(output: OutputStream, status: Int, type: String, body: String) {
        val bytes = body.toByteArray()
        output.write(
            ("HTTP/1.1 $status ${if (status < 300) "OK" else "Error"}\r\nContent-Type: $type; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray()
        )
        output.write(bytes)
        output.flush()
    }

    private fun redirect(output: OutputStream, to: String) {
        output.write("HTTP/1.1 303 See Other\r\nLocation: $to\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        output.flush()
    }

    /** Sends a file or content:// item, honouring Range so players can seek. */
    private fun serve(output: OutputStream, request: Request, uri: Uri, download: Boolean = false) {
        val resolver = app.contentResolver
        val descriptor = resolver.openFileDescriptor(uri, "r") ?: return send(output, 404, "text/plain", "Gone")
        descriptor.use { fd ->
            val size = fd.statSize
            val name = displayName(app, uri)
            val range = if (size > 0) parseRange(request.headers["range"], size) else null
            val from = range?.first ?: 0
            val length = if (range != null) range.last - range.first + 1 else size
            val head = buildString {
                append(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                append("Content-Type: ${mimeOf(name).takeIf { it != "*/*" } ?: "application/octet-stream"}\r\n")
                append("Accept-Ranges: bytes\r\n")
                // the Cast receiver loads from another origin
                append("Access-Control-Allow-Origin: *\r\n")
                if (length >= 0) append("Content-Length: $length\r\n")
                if (range != null) append("Content-Range: bytes ${range.first}-${range.last}/$size\r\n")
                if (download) append("Content-Disposition: attachment; filename=\"${name.replace("\"", "")}\"\r\n")
                append("Connection: close\r\n\r\n")
            }
            output.write(head.toByteArray())
            if (request.method == "HEAD") return output.flush()
            java.io.FileInputStream(fd.fileDescriptor).use { stream ->
                stream.channel.position(from)
                val buffer = ByteArray(64 * 1024)
                var left = if (length >= 0) length else Long.MAX_VALUE
                while (left > 0) {
                    val count = stream.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    left -= count
                }
            }
            output.flush()
        }
    }

    // endregion

    // region Wi-Fi transfer

    private fun safeFolder(relative: String?): File {
        val root = if (Storage.hasAccess(app)) Storage.root else File(Storage.root, "Download/StreamQube")
        val folder = File(root, relative.orEmpty()).canonicalFile
        return if (folder.path.startsWith(root.canonicalPath) && folder.isDirectory) folder else root
    }

    private fun relative(file: File): String {
        val root = if (Storage.hasAccess(app)) Storage.root else File(Storage.root, "Download/StreamQube")
        return file.canonicalPath.removePrefix(root.canonicalPath).trimStart('/')
    }

    private fun transfer(output: OutputStream, request: Request, action: String) {
        when (action) {
            "get" -> {
                val folder = safeFolder(request.query["p"]?.substringBeforeLast('/', ""))
                val file = File(folder, request.query["p"].orEmpty().substringAfterLast('/'))
                if (!file.isFile) return send(output, 404, "text/plain", "Not found")
                serve(output, request, Uri.fromFile(file), download = true)
            }
            "upload" -> {
                val folder = safeFolder(request.query["p"])
                val saved = receive(request, folder)
                Storage.rescan(app, *saved.map { it.absolutePath }.toTypedArray())
                redirect(output, "/t/$key/?p=" + URLEncoder.encode(relative(folder), "UTF-8"))
            }
            else -> send(output, 200, "text/html", page(safeFolder(request.query["p"])))
        }
    }

    private fun esc(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun page(folder: File): String {
        val here = relative(folder)
        val items = folder.listFiles().orEmpty().filter { !it.name.startsWith('.') }
            .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
        val rows = items.joinToString("") { file ->
            val path = URLEncoder.encode(relative(file), "UTF-8")
            if (file.isDirectory) "<li class=d><a href=\"?p=$path\">📁 ${esc(file.name)}</a></li>"
            else "<li><a href=\"get?p=$path\">${esc(file.name)}</a><span>${android.text.format.Formatter.formatShortFileSize(app, file.length())}</span></li>"
        }
        val up = if (here.isEmpty()) "" else "<a class=up href=\"?p=${URLEncoder.encode(here.substringBeforeLast('/', ""), "UTF-8")}\">⬆ Up</a>"
        return """<!DOCTYPE html><html><head><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1">
            <title>StreamQube Wi-Fi transfer</title><style>
            body{font-family:system-ui,sans-serif;max-width:900px;margin:24px auto;padding:0 16px;background:#111;color:#eee}
            a{color:#8ab4f8;text-decoration:none}ul{list-style:none;padding:0}li{display:flex;justify-content:space-between;padding:10px 8px;border-bottom:1px solid #2a2a2a}
            li span{opacity:.6}form{background:#1d1d1d;padding:16px;border-radius:12px;margin:16px 0}.up{display:inline-block;margin:8px 0}
            button{background:#8ab4f8;border:0;border-radius:18px;padding:8px 18px;font-weight:600;cursor:pointer}</style></head><body>
            <h2>StreamQube · /${esc(here)}</h2>
            <form method=post enctype="multipart/form-data" action="upload?p=${URLEncoder.encode(here, "UTF-8")}">
            <b>Send files to the phone (into this folder)</b><br><br><input type=file name=f multiple> <button>Upload</button></form>
            $up<ul>$rows</ul></body></html>"""
    }

    /** Reads a multipart/form-data upload, streaming each file to disk. */
    private fun receive(request: Request, folder: File): List<File> {
        val boundary = request.headers["content-type"]?.substringAfter("boundary=", "")?.trim('"') ?: return emptyList()
        if (boundary.isEmpty()) return emptyList()
        val input = request.body
        val delimiter = "\r\n--$boundary".toByteArray()
        val saved = mutableListOf<File>()
        // skip the preamble up to the first boundary line
        readLine(input) ?: return saved
        while (true) {
            val headers = mutableListOf<String>()
            while (true) {
                val header = readLine(input) ?: return saved
                if (header.isEmpty()) break
                headers += header
            }
            val disposition = headers.firstOrNull { it.lowercase().startsWith("content-disposition") }.orEmpty()
            val name = Regex("""filename="([^"]*)"""").find(disposition)?.groupValues?.get(1)
                ?.substringAfterLast('/')?.substringAfterLast('\\')
            val target = if (!name.isNullOrBlank()) Storage.freeName(folder, renamed(name, name) ?: "upload") else null
            val sink = target?.outputStream()
            val end = copyUntil(input, delimiter, sink)
            sink?.close()
            if (target != null) {
                if (target.length() == 0L && name.isNullOrBlank()) target.delete() else saved += target
            }
            if (!end) return saved
            // after the delimiter: "--" ends the form, otherwise a line break starts the next part
            val after = readLine(input) ?: return saved
            if (after.startsWith("--")) return saved
        }
    }

    private fun readLine(input: InputStream): String? {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0) return null
            if (c == '\n'.code) return bytes.toString("UTF-8").trimEnd('\r')
            bytes.write(c)
            if (bytes.size() > 8192) return null
        }
    }

    /** Copies until [delimiter], which is consumed. Returns false if the stream ended first. */
    private fun copyUntil(input: InputStream, delimiter: ByteArray, sink: OutputStream?): Boolean {
        val size = delimiter.size
        val ring = ByteArray(size)
        var filled = 0
        var head = 0 // oldest byte once the ring is full
        val last = delimiter[size - 1]
        val out = sink?.buffered(256 * 1024)
        try {
            while (true) {
                val c = input.read()
                if (c < 0) return false
                val b = c.toByte()
                if (filled < size) {
                    ring[filled++] = b
                } else {
                    out?.write(ring[head].toInt())
                    ring[head] = b
                    head = (head + 1) % size
                }
                // only a byte equal to the delimiter's last one can complete it
                if (filled == size && b == last) {
                    var match = true
                    for (i in 0 until size) {
                        if (ring[(head + i) % size] != delimiter[i]) { match = false; break }
                    }
                    if (match) return true
                }
            }
        } finally {
            out?.flush()
        }
    }

    // endregion
}
