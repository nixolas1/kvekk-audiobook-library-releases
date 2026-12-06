package app.mybooks.downloads

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** [needsStorageAccess] means the user must (re)grant a folder; staged data is kept for a retry. */
internal class PublishException(message: String, val needsStorageAccess: Boolean = false, cause: Throwable? = null) :
    IOException(message, cause)

/** Copies a staged file into the user's destination and verifies it. Implementations never delete foreign files. */
internal interface AssetPublisher {
    /** Null if [destination] is usable, otherwise a reason. */
    fun checkWritable(destination: String): String?

    /**
     * Writes [src] as [name] inside [bookDir] under [destination]. [onCreated] receives the new
     * document's URI before any bytes are written so a crash can clean it up. A file that fails
     * verification is deleted again. [checkActive] throws if the caller was cancelled.
     */
    fun publish(
        destination: String, bookDir: String, src: File, name: String, mime: String,
        onCreated: (String) -> Unit, onProgress: (Long) -> Unit, checkActive: () -> Unit,
    ): DownloadedAudio

    /** Deletes one document this app created. Never recursive; failures are ignored. */
    fun deleteCreated(uri: String)
}

internal class SafPublisher(private val context: Context) : AssetPublisher {
    private val resolver get() = context.contentResolver

    override fun checkWritable(destination: String): String? = try {
        val root = DocumentFile.fromTreeUri(context, Uri.parse(destination))
        when {
            root == null || !root.exists() -> "The chosen audiobook folder is no longer available."
            !root.isDirectory -> "The chosen audiobook location is not a folder."
            !root.canWrite() -> "The app no longer has permission to write to the chosen folder."
            else -> null
        }
    } catch (_: SecurityException) {
        "The app no longer has permission to write to the chosen folder."
    }

    override fun publish(
        destination: String, bookDir: String, src: File, name: String, mime: String,
        onCreated: (String) -> Unit, onProgress: (Long) -> Unit, checkActive: () -> Unit,
    ): DownloadedAudio {
        checkWritable(destination)?.let { throw PublishException(it, needsStorageAccess = true) }
        var created: DocumentFile? = null
        try {
            val root = DocumentFile.fromTreeUri(context, Uri.parse(destination))!!
            val dir = ensureDir(root, FileNames.sanitize(bookDir))
            val finalName = uniqueName(dir, FileNames.sanitize(name))
            val createMime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(FileNames.extension(finalName))
                ?: "application/octet-stream"
            val doc = dir.createFile(createMime, finalName)
                ?: throw PublishException("The destination folder refused to create a file.")
            created = doc
            onCreated(doc.uri.toString())

            val sha = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            (resolver.openOutputStream(doc.uri, "w") ?: throw PublishException("Could not open the destination file.")).use { out ->
                src.inputStream().use { input ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        checkActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        sha.update(buf, 0, n)
                        copied += n
                        onProgress(copied)
                    }
                }
                out.flush()
                (out as? FileOutputStream)?.let { runCatching { it.fd.sync() } }
            }
            // Verify what the provider actually stored: size, then a read-back digest.
            val stored = DocumentFile.fromSingleUri(context, doc.uri)
            if (stored == null || stored.length() != src.length()) {
                throw PublishException("The destination reported a different file size after copying.")
            }
            val check = MessageDigest.getInstance("SHA-256")
            (resolver.openInputStream(doc.uri) ?: throw PublishException("The copied file cannot be read back.")).use { input ->
                digest(input, check, checkActive)
            }
            if (!check.digest().contentEquals(sha.digest())) {
                throw PublishException("The copied file did not match the original and was removed.")
            }
            return DownloadedAudio(doc.uri.toString(), doc.name ?: finalName, mime)
        } catch (e: Throwable) {
            created?.let { runCatching { it.delete() } }
            when {
                e is PublishException -> throw e
                e is SecurityException -> throw PublishException(
                    "The app no longer has permission to write to the chosen folder.", true, e,
                )
                e is IOException && (e.message?.contains("ENOSPC") == true || e.message?.contains("No space") == true) ->
                    throw PublishException("The destination is out of storage space.", cause = e)
                e is IOException -> throw PublishException("Copying to the chosen folder failed.", cause = e)
                else -> throw e
            }
        }
    }

    override fun deleteCreated(uri: String) {
        runCatching { DocumentFile.fromSingleUri(context, Uri.parse(uri))?.takeIf { it.isFile }?.delete() }
    }

    private fun digest(input: InputStream, md: MessageDigest, checkActive: () -> Unit) {
        val buf = ByteArray(128 * 1024)
        while (true) {
            checkActive()
            val n = input.read(buf)
            if (n < 0) return
            md.update(buf, 0, n)
        }
    }

    private fun ensureDir(root: DocumentFile, name: String): DocumentFile {
        var candidate = name
        for (i in 1..50) {
            val existing = root.findFile(candidate)
            if (existing == null) {
                return root.createDirectory(candidate) ?: throw PublishException("Could not create the book folder.")
            }
            if (existing.isDirectory) return existing
            candidate = FileNames.withSuffix(name, i + 1)
        }
        throw PublishException("Could not choose a folder name for this book.")
    }

    private fun uniqueName(dir: DocumentFile, name: String): String {
        var candidate = name
        var n = 1
        while (dir.findFile(candidate) != null) {
            if (++n > 500) throw PublishException("Too many files with the same name in the book folder.")
            candidate = FileNames.withSuffix(name, n)
        }
        return candidate
    }
}
