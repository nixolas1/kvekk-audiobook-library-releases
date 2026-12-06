package app.mybooks.sources.audiobookshelf

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Private persistent artwork: no remote URLs, headers, tokens or raw identities are filenames. */
internal class AudiobookshelfCoverCache(private val directory: File, private val validImage: (ByteArray) -> Boolean) {
    private val lock = Mutex()
    fun cached(scope: String): String? = file(scope).takeIf { it.isFile && it.length() in 1..MAX_BYTES }?.toURI()?.toString()
    suspend fun load(scope: String, isCurrent: () -> Boolean, fetch: suspend () -> ByteArray?): String? = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!isCurrent()) return@withLock null
            cached(scope)?.let { return@withLock it }
            try {
                val bytes = fetch() ?: return@withLock null
                if (bytes.size > MAX_BYTES || !isRaster(bytes) || !validImage(bytes) || !isCurrent()) return@withLock null
                directory.mkdirs()
                val target = file(scope)
                val temporary = File.createTempFile("cover-", ".part", directory)
                try {
                    temporary.outputStream().use { output -> output.write(bytes); output.flush() }
                    if (!isCurrent()) return@withLock null
                    Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } finally { temporary.delete() }
                if (isCurrent()) target.toURI().toString() else null
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null } // Optional artwork never prevents browsing/importing/listening.
        }
    }
    private fun file(scope: String) = File(directory, MessageDigest.getInstance("SHA-256").digest(scope.toByteArray()).joinToString("") { "%02x".format(it) } + ".image")
    companion object {
        const val MAX_BYTES = 4L * 1024 * 1024
        fun scope(endpoint: String, connection: String, account: String, library: String, item: String): String =
            listOf(endpoint, connection, account, library, item).joinToString("\u0000")
        fun isRaster(bytes: ByteArray): Boolean =
            (bytes.size >= 8 && bytes.copyOfRange(0, 8).contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))) ||
            (bytes.size >= 3 && bytes[0] == (-1).toByte() && bytes[1] == (-40).toByte() && bytes[2] == (-1).toByte()) ||
            (bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" && String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP")
    }
}
