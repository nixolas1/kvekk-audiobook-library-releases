package app.mybooks.data

import android.app.RecoverableSecurityException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File

/** Exact document/file authority only; a readable URI or same provider never implies write access. */
internal class AndroidAudioDeletionAccess(private val context: Context,
    private val protectedDelete: (suspend (AudioFileDeletionItem) -> Boolean)?,
    private val protectedExists: (suspend (AudioFileDeletionItem) -> Boolean)?) : AudioDeletionAccess {
    private val resolver get() = context.contentResolver
    private val aliases = context.getSharedPreferences("audio-file-delete-access-v1", Context.MODE_PRIVATE)
    private fun externalId(uri: Uri): String? = when {
        uri.scheme == "file" -> runCatching {
            val root = Environment.getExternalStorageDirectory().canonicalFile
            val file = File(requireNotNull(uri.path)).canonicalFile
            file.path.takeIf { it.startsWith(root.path + "/") }?.let { "primary:" + it.removePrefix(root.path + "/") }
        }.getOrNull()
        uri.authority == "com.android.externalstorage.documents" && DocumentsContract.isDocumentUri(context, uri) -> runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
        else -> null
    }
    private fun mediaIdentity(uri: Uri): String {
        val document = runCatching { MediaStore.getDocumentUri(context, uri) }.getOrNull()
        return if (document != null && DocumentsContract.isDocumentUri(context, document))
            externalId(document)?.let { "external:$it" }
                ?: "media-document:${document.authority}:${DocumentsContract.getDocumentId(document)}" else "media:$uri"
    }
    override fun identity(uri: String): String = runCatching {
        val parsed = Uri.parse(uri)
        // External-storage document IDs already identify the exact filesystem target.
        // Avoid a MediaStore round trip for every MP3 on every reference comparison.
        externalId(parsed)?.let { return@runCatching "external:$it" }
        if (Build.VERSION.SDK_INT >= 29 && DocumentsContract.isDocumentUri(context, parsed)) {
            runCatching { MediaStore.getMediaUri(context, parsed) }.getOrNull()?.takeIf { mediaAudioItemId(it.toString()) != null }
                ?.let { return@runCatching mediaIdentity(it) }
        }
        when {
            parsed.scheme == "file" -> "file:" + File(requireNotNull(parsed.path)).canonicalPath
            DocumentsContract.isDocumentUri(context, parsed) -> "document:${parsed.authority}:${DocumentsContract.getDocumentId(parsed)}"
            parsed.authority == MediaStore.AUTHORITY -> mediaIdentity(parsed.buildUpon().clearQuery().fragment(null).build())
            else -> parsed.normalizeScheme().toString()
        }
    }.getOrDefault(uri)
    override fun sharingKeys(uri: String, identity: String): Set<String> {
        val parsed = Uri.parse(uri)
        val audioId = when (parsed.authority) {
            MediaStore.AUTHORITY -> parsed.buildUpon().clearQuery().fragment(null).build().toString().let(::mediaAudioItemId)
            "com.android.providers.media.documents" -> runCatching {
                DocumentsContract.getDocumentId(parsed).takeIf { it.startsWith("audio:") }?.substringAfter(':')?.toLongOrNull()
            }.getOrNull()
            else -> null
        }
        // If the media volume cannot be resolved, keep possible aliases conservatively.
        return if (audioId == null) setOf(identity) else setOf(identity, "possible-audio-row:$audioId")
    }
    override fun couldShare(first: String, second: String): Boolean =
        sharingKeys(first, identity(first)).any { it in sharingKeys(second, identity(second)) }
    private fun effective(original: String): Uri {
        val replacement = aliases.getString(original, null)
        return Uri.parse(replacement?.takeIf { identity(it) == identity(original) } ?: original)
    }
    private fun permission(uri: Uri, flags: Int) = context.checkUriPermission(uri, Process.myPid(), Process.myUid(), flags) == PackageManager.PERMISSION_GRANTED
    private fun audio(name: String, mime: String?) = isAudioFile(name) || mime?.startsWith("audio/") == true
    private fun needs(file: AudioFileDeletionItem, reason: String) = AudioFileInspection(
        if (Uri.parse(file.uri).authority == MediaStore.AUTHORITY && Build.VERSION.SDK_INT >= 30) AudioFileDeleteAccess.NeedsMediaStoreAccess else AudioFileDeleteAccess.NeedsWriteAccess, reason = reason)

    override suspend fun inspect(file: AudioFileDeletionItem): AudioFileInspection {
        if (file.offlinePackage) {
            if (file.packageId == null || protectedDelete == null || protectedExists == null) return AudioFileInspection(AudioFileDeleteAccess.Unsupported, reason = "This offline package has no verified removal handler; kept.")
            return if (protectedExists.invoke(file)) AudioFileInspection(AudioFileDeleteAccess.Ready, "package:${file.packageId}") else AudioFileInspection(AudioFileDeleteAccess.Missing)
        }
        val uri = effective(file.uri)
        if (uri.scheme == "file") {
            val target = File(requireNotNull(uri.path))
            if (!target.exists()) {
                val parent = target.parentFile
                return if (parent?.exists() == true && parent.canRead()) AudioFileInspection(AudioFileDeleteAccess.Missing)
                    else needs(file, "Choose the original file or its containing folder with write access.")
            }
            if (!target.isFile || !audio(target.name, null)) return AudioFileInspection(AudioFileDeleteAccess.Unsupported, reason = "Only the reviewed audio file can be removed; kept.")
            val canonical = target.canonicalFile
            val stamp = runCatching { android.system.Os.stat(canonical.path).let { "${it.st_dev}:${it.st_ino}:${it.st_size}:${it.st_mtime}" } }
                .getOrElse { "${canonical.path}:${canonical.length()}:${canonical.lastModified()}" }
            return if (target.canWrite() && target.parentFile?.canWrite() == true) AudioFileInspection(AudioFileDeleteAccess.Ready, stamp, target.name)
                else needs(file, "Choose the original file or its containing folder with write access.")
        }
        val document = DocumentsContract.isDocumentUri(context, uri)
        val media = uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY
        if (media && mediaAudioItemId(uri.toString()) == null) return AudioFileInspection(AudioFileDeleteAccess.Unsupported, reason = "Only an individual audio item can be removed; collection and query links are kept.")
        if (!document && !media) return AudioFileInspection(AudioFileDeleteAccess.Unsupported, reason = "This is not a deletable local audio file; kept.")
        try {
            val projection = if (document) arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_FLAGS, DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                else arrayOf(MediaStore.MediaColumns._ID, OpenableColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, OpenableColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
            resolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return AudioFileInspection(AudioFileDeleteAccess.Missing)
                if (cursor.count != 1) return AudioFileInspection(AudioFileDeleteAccess.Unsupported, reason = "The provider returned multiple files; kept.")
                fun string(column: String) = cursor.getColumnIndex(column).takeIf { it >= 0 }?.let { cursor.getString(it) }
                fun number(column: String) = cursor.getColumnIndex(column).takeIf { it >= 0 }?.let { if (cursor.isNull(it)) null else cursor.getLong(it) }
                if (document && string(DocumentsContract.Document.COLUMN_DOCUMENT_ID) != DocumentsContract.getDocumentId(uri))
                    return AudioFileInspection(AudioFileDeleteAccess.Unsupported, reason = "The provider returned a different file; kept.")
                if (media && number(MediaStore.MediaColumns._ID) != mediaAudioItemId(uri.toString()))
                    return AudioFileInspection(AudioFileDeleteAccess.Unsupported, reason = "The provider returned a different audio item; kept.")
                val name = string(OpenableColumns.DISPLAY_NAME) ?: file.name
                val mime = string(if (document) DocumentsContract.Document.COLUMN_MIME_TYPE else MediaStore.MediaColumns.MIME_TYPE)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR || !audio(name, mime) || media && mime?.startsWith("audio/") != true) return AudioFileInspection(AudioFileDeleteAccess.Unsupported, reason = "Only audio files can be removed; folders and other files stay untouched.")
                val supportsDelete = !document || number(DocumentsContract.Document.COLUMN_FLAGS)?.let { it and DocumentsContract.Document.FLAG_SUPPORTS_DELETE.toLong() != 0L } == true
                val stamp = "${identity(file.uri)}:$name:${number(OpenableColumns.SIZE)}:${number(if (document) DocumentsContract.Document.COLUMN_LAST_MODIFIED else MediaStore.MediaColumns.DATE_MODIFIED)}"
                return if (permission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION) && supportsDelete) AudioFileInspection(AudioFileDeleteAccess.Ready, stamp, name)
                    else needs(file, if (!supportsDelete) "This provider does not allow deleting this file." else "Write access is required for this exact original file.").copy(name = name, stamp = stamp)
            }
            return needs(file, "The provider could not verify this file; kept.")
        } catch (_: SecurityException) { return needs(file, "Write access is required for this exact original file.") }
    }

    override suspend fun delete(file: AudioFileDeletionItem): AudioPlatformDeletion {
        if (file.offlinePackage) return AudioPlatformDeletion(protectedDelete?.invoke(file) == true)
        val uri = effective(file.uri)
        return try {
            val deleted = when {
                uri.scheme == "file" -> File(requireNotNull(uri.path)).delete()
                DocumentsContract.isDocumentUri(context, uri) -> DocumentsContract.deleteDocument(resolver, uri)
                uri.authority == MediaStore.AUTHORITY && mediaAudioItemId(uri.toString()) != null -> resolver.delete(uri, null, null) > 0
                else -> false
            }
            AudioPlatformDeletion(deleted, authoritativeReceipt = deleted && DocumentsContract.isDocumentUri(context, uri))
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException) AudioPlatformDeletion(false, e.userAction.actionIntent.intentSender, "Android approval is needed for this exact file.")
            else AudioPlatformDeletion(false, message = "Write access changed; choose the original file again.")
        }
    }

    override suspend fun grant(original: String, granted: String): Boolean {
        val originalUri = Uri.parse(original)
        val grant = Uri.parse(granted)
        val target = if (DocumentsContract.isTreeUri(grant)) {
            val documentId = if (DocumentsContract.isDocumentUri(context, originalUri)) runCatching { DocumentsContract.getDocumentId(originalUri) }.getOrNull()
                else externalId(originalUri)
            if (documentId == null || (originalUri.scheme != "file" && originalUri.authority != grant.authority)) return false
            val rootId = runCatching { DocumentsContract.getTreeDocumentId(grant) }.getOrNull() ?: return false
            val candidate = DocumentsContract.buildDocumentUriUsingTree(grant, documentId)
            val root = DocumentsContract.buildDocumentUriUsingTree(grant, rootId)
            val isChild = rootId == documentId || Build.VERSION.SDK_INT >= 29 &&
                runCatching { DocumentsContract.isChildDocument(resolver, root, candidate) }.getOrDefault(false)
            // Before API 29, other providers need an exact-file grant when ancestry cannot be proved.
            // Some external-storage providers omit isChildDocument. Their documented path IDs can still prove exact ancestry.
            val externalChild = grant.authority == "com.android.externalstorage.documents" &&
                documentId.split('/').none { it == ".." || it == "." } && (documentId == rootId || documentId.startsWith(rootId.trimEnd('/') + "/") || rootId.endsWith(":") && documentId.startsWith(rootId))
            if (!isChild && !externalChild) return false
            candidate
        } else grant
        if (identity(original) != identity(target.toString())) return false
        // Persist only after the exact target was proved. A read-only result cannot authorize deletion.
        runCatching { resolver.takePersistableUriPermission(grant, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        if (!permission(target, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) return false
        val inspection = inspect(AudioFileDeletionItem(target.toString(), target.lastPathSegment ?: "Audio file", false, emptySet(), AudioFileDeleteAccess.Unsupported))
        if (inspection.access != AudioFileDeleteAccess.Ready) return false
        aliases.edit().putString(original, target.toString()).commit()
        return true
    }
}
