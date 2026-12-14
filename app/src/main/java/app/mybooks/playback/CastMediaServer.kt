package app.mybooks.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.SystemClock
import java.io.BufferedInputStream
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore

/** A single `Range` request resolved against a file of known size. */
internal sealed interface ByteRange {
    data object Whole : ByteRange
    data class Part(val start: Long, val endInclusive: Long) : ByteRange
    data object Unsatisfiable : ByteRange
}

/** Single-range `bytes=` parsing; multiple ranges and unknown units fall back to the whole file. */
internal fun parseByteRange(header: String?, size: Long): ByteRange {
    val spec = header?.trim()?.takeIf { it.startsWith("bytes=", ignoreCase = true) }?.substring(6)?.trim()
        ?: return ByteRange.Whole
    if (',' in spec || size < 0) return ByteRange.Whole
    val dash = spec.indexOf('-').takeIf { it >= 0 } ?: return ByteRange.Whole
    val first = spec.substring(0, dash).trim()
    val last = spec.substring(dash + 1).trim()
    if (first.isEmpty()) {
        val suffix = last.toLongOrNull() ?: return ByteRange.Whole
        if (suffix <= 0 || size == 0L) return ByteRange.Unsatisfiable
        return ByteRange.Part((size - suffix).coerceAtLeast(0), size - 1)
    }
    val start = first.toLongOrNull() ?: return ByteRange.Whole
    val end = if (last.isEmpty()) size - 1 else last.toLongOrNull()?.coerceAtMost(size - 1) ?: return ByteRange.Whole
    if (start >= size || end < start) return ByteRange.Unsatisfiable
    return ByteRange.Part(start, end)
}

/** MIME type a Cast receiver needs for a track; the receiver refuses items without one. */
internal fun castMimeType(path: String?, resolverType: () -> String? = { null }): String {
    val extension = path?.substringAfterLast('/')?.substringAfterLast('.', "")?.lowercase().orEmpty()
    return when (extension) {
        "mp3" -> "audio/mpeg"
        "m4a", "m4b", "mp4", "m4p" -> "audio/mp4"
        "aac" -> "audio/aac"
        "ogg", "oga", "opus" -> "audio/ogg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "webm", "weba" -> "audio/webm"
        "m3u8" -> "application/x-mpegURL"
        "mpd" -> "application/dash+xml"
        else -> resolverType()?.takeIf { it.startsWith("audio/") || it == "video/mp4" } ?: "audio/mpeg"
    }
}

/**
 * Whether a local URI may be served to the LAN. Pure so it can be tested: [fileRoots] are canonical app-owned
 * audio/cover directories, [deniedRoots] sit inside them but must never be shared, [grants] are the app's
 * persisted SAF permission URIs (tree or document).
 */
internal fun isCastableSource(scheme: String?, path: String?, uri: String, fileRoots: List<java.io.File>,
    deniedRoots: List<java.io.File>, grants: List<String>): Boolean = when (scheme) {
    "file" -> path != null && runCatching {
        val file = java.io.File(path).canonicalFile
        fun inside(root: java.io.File) = file.path == root.path || file.path.startsWith(root.path + java.io.File.separator)
        fileRoots.any(::inside) && deniedRoots.none(::inside)
    }.getOrDefault(false)
    "content" -> '\u0000' !in uri && "/../" !in uri && grants.any { uri == it || uri.startsWith("$it/") }
    else -> false
}

/**
 * Serves the playing book's local files (`file://` and `content://`) to a Cast receiver on the same network,
 * which cannot read the phone's storage itself. Only registered tracks are reachable, under an unguessable
 * per-instance token, and only for GET/HEAD with byte ranges so the receiver can seek.
 */
internal class CastMediaServer(private val context: Context) {
    private class Entry(val uri: Uri, val mime: String)
    private val token = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    private val entries = ConcurrentHashMap<String, Entry>()
    private val keys = ConcurrentHashMap<String, String>()
    @Volatile private var socket: ServerSocket? = null
    private var workers: ExecutorService? = null

    private companion object {
        const val MAX_CONNECTIONS = 8
        const val HEAD_DEADLINE_MS = 10_000L
        const val IO_TIMEOUT_MS = 30_000
    }

    /** A receiver-reachable URL for [uri], or null when the phone has no local network address. */
    @Synchronized fun urlFor(uri: Uri, mime: String): Uri? {
        if (!isAllowed(uri)) return null
        val host = localAddress() ?: return null
        val server = socket?.takeIf { it.inetAddress == host } ?: start(host) ?: return null
        val key = keys.getOrPut(uri.toString()) { "${keys.size}" }
        entries[key] = Entry(uri, mime)
        val extension = mime.substringAfter('/').substringBefore(';').let { if (it == "mpeg") "mp3" else if (it == "mp4") "m4a" else it }
        val literal = if (host is Inet4Address) host.hostAddress else "[${host.hostAddress?.substringBefore('%')}]"
        return Uri.parse("http://$literal:${server.localPort}/$token/$key.$extension")
    }

    /** Only the app's own storage and SAF trees the user granted to this app; never arbitrary file:// or content:// URIs. */
    private fun isAllowed(uri: Uri): Boolean {
        fun canonical(file: java.io.File?) = file?.let { runCatching { it.canonicalFile }.getOrNull() }
        val roots = listOfNotNull(canonical(context.filesDir), canonical(java.io.File(context.noBackupFilesDir, "audiobookshelf-covers"))) +
            context.getExternalFilesDirs(null).orEmpty().mapNotNull(::canonical)
        val denied = listOf("sources", "kobo-metadata", "chapter-cache").mapNotNull { canonical(java.io.File(context.filesDir, it)) }
        val grants = if (uri.scheme == "content") context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri.toString() } else emptyList()
        return isCastableSource(uri.scheme, uri.path, uri.toString(), roots, denied, grants)
    }

    @Synchronized fun stop() {
        runCatching { socket?.close() }
        socket = null
        workers?.shutdownNow()
        workers = null
        entries.clear(); keys.clear()
    }

    private fun start(host: InetAddress): ServerSocket? {
        stop()
        // Listen only on the address handed to the receiver; loopback, cellular and VPN interfaces never reach the parser.
        val server = runCatching { ServerSocket(0, 16, host) }.getOrNull() ?: return null
        val pool = Executors.newCachedThreadPool { Thread(it, "cast-media").apply { isDaemon = true } }
        val slots = Semaphore(MAX_CONNECTIONS)
        socket = server; workers = pool
        pool.execute {
            while (!server.isClosed) {
                val client = try { server.accept() } catch (_: IOException) { break }
                // Served connections have a fixed bound; an excess socket closes before a byte of it is read.
                if (!slots.tryAcquire()) { runCatching { client.close() }; continue }
                // Receivers routinely drop a connection mid-body and reopen it with a Range; that ends only this request.
                runCatching { pool.execute { runCatching { client.use(::serve) }.also { slots.release() } } }
                    .onFailure { slots.release(); runCatching { client.close() } }
            }
        }
        return server
    }

    private fun serve(client: Socket) {
        client.soTimeout = IO_TIMEOUT_MS
        val input = BufferedInputStream(client.getInputStream())
        // The head is parsed before the token is checked, so it gets one overall deadline instead of a fresh
        // idle timeout per read; a peer without a token cannot hold a worker past it.
        val deadline = SystemClock.elapsedRealtime() + HEAD_DEADLINE_MS
        val requestLine = readLine(input, client, deadline) ?: return
        val headers = generateSequence { readLine(input, client, deadline)?.takeIf { it.isNotEmpty() } }.take(64)
            .mapNotNull { line -> line.indexOf(':').takeIf { it > 0 }?.let { line.substring(0, it).trim().lowercase() to line.substring(it + 1).trim() } }
            .toMap()
        client.soTimeout = IO_TIMEOUT_MS
        val out = client.getOutputStream()
        val parts = requestLine.split(' ')
        val method = parts.getOrNull(0).orEmpty()
        if (method != "GET" && method != "HEAD") return respond(out, "405 Method Not Allowed")
        val segments = parts.getOrNull(1).orEmpty().substringBefore('?').trim('/').split('/')
        if (segments.size != 2 || !MessageDigest.isEqual(segments[0].toByteArray(), token.toByteArray())) return respond(out, "404 Not Found")
        val entry = entries[segments[1].substringBefore('.')] ?: return respond(out, "404 Not Found")
        val descriptor = runCatching { context.contentResolver.openFileDescriptor(entry.uri, "r") }.getOrNull()
            ?: return respond(out, "404 Not Found")
        descriptor.use {
            val size = it.statSize
            FileInputStream(it.fileDescriptor).use { file ->
                when (val range = parseByteRange(headers["range"], size)) {
                    ByteRange.Unsatisfiable -> respond(out, "416 Range Not Satisfiable", "Content-Range: bytes */$size")
                    ByteRange.Whole -> {
                        respond(out, "200 OK", "Content-Type: ${entry.mime}", "Accept-Ranges: bytes",
                            *(if (size >= 0) arrayOf("Content-Length: $size") else emptyArray()))
                        if (method == "GET") copy(file, out, if (size >= 0) size else Long.MAX_VALUE)
                    }
                    is ByteRange.Part -> {
                        val length = range.endInclusive - range.start + 1
                        respond(out, "206 Partial Content", "Content-Type: ${entry.mime}", "Accept-Ranges: bytes",
                            "Content-Length: $length", "Content-Range: bytes ${range.start}-${range.endInclusive}/$size")
                        if (method == "GET") { file.channel.position(range.start); copy(file, out, length) }
                    }
                }
            }
        }
        out.flush()
    }

    private fun respond(out: OutputStream, status: String, vararg headers: String) {
        val head = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            headers.forEach { append(it).append("\r\n") }
            if (headers.none { it.startsWith("Content-Length") } && !status.startsWith("200")) append("Content-Length: 0\r\n")
            append("Access-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n")
        }
        out.write(head.toByteArray(Charsets.US_ASCII))
    }

    private fun copy(input: InputStream, out: OutputStream, length: Long) {
        val buffer = ByteArray(64 * 1024)
        var remaining = length
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) break
            out.write(buffer, 0, read)
            remaining -= read
        }
    }

    /** The socket timeout shrinks to the time left before [deadline], so a dripped line still ends at the deadline. */
    private fun readLine(input: InputStream, client: Socket, deadline: Long): String? {
        val line = StringBuilder()
        while (line.length < 8192) {
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) throw SocketTimeoutException("Request head deadline")
            client.soTimeout = remaining.coerceAtMost(IO_TIMEOUT_MS.toLong()).toInt()
            when (val c = input.read()) {
                -1 -> return line.takeIf { it.isNotEmpty() }?.toString()
                '\n'.code -> return line.toString().trimEnd('\r')
                else -> line.append(c.toChar())
            }
        }
        return null
    }

    /** The Wi-Fi/Ethernet address a receiver on the same LAN can reach; never a cellular address. */
    private fun localAddress(): InetAddress? {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION") val networks = connectivity?.allNetworks.orEmpty()
        val local = networks.filter { network ->
            connectivity?.getNetworkCapabilities(network)?.let {
                it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            } == true
        }.flatMap { connectivity?.getLinkProperties(it)?.linkAddresses.orEmpty().map { link -> link.address } }
        local.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.let { return it }
        local.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }?.let { return it }
        return runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && (it.name.startsWith("wlan") || it.name.startsWith("eth")) }
                .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
        }.getOrNull()
    }
}
