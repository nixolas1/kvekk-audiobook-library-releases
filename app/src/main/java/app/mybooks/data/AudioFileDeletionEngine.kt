package app.mybooks.data

import android.content.Context
import android.content.IntentSender
import kotlinx.coroutines.*
import java.security.MessageDigest

enum class AudioFileDeleteAccess { Ready, Missing, NeedsWriteAccess, NeedsMediaStoreAccess, Shared, Unsupported }
enum class AudioFileDeleteStatus { Deleted, Missing, NeedsAccess, Shared, Changed, Failed }
data class AudioFileDeletionItem(val uri: String, val name: String, val managed: Boolean, val bookIds: Set<String>,
    val access: AudioFileDeleteAccess, val reason: String? = null, val offlinePackage: Boolean = false, val packageId: String? = null,
    internal val identity: String = uri, internal val stamp: String? = null, internal val references: Map<String, Set<String>> = emptyMap())
data class AudioFileDeletionPlan(val bookIds: Set<String>, val files: List<AudioFileDeletionItem>)
data class AudioFileDeleteOutcome(val file: AudioFileDeletionItem, val status: AudioFileDeleteStatus, val message: String? = null, val recovery: IntentSender? = null)
data class AudioFileDeletionResult(val items: List<AudioFileDeleteOutcome>, val cancelled: Boolean = false) { val completed: Boolean get() = !cancelled }
internal data class AudioFileInspection(val access: AudioFileDeleteAccess, val stamp: String? = null, val name: String? = null, val reason: String? = null)
internal data class AudioPlatformDeletion(val deleted: Boolean, val recovery: IntentSender? = null, val message: String? = null, val authoritativeReceipt: Boolean = false)
internal interface AudioDeletionAccess {
    fun identity(uri: String): String
    fun couldShare(first: String, second: String): Boolean = identity(first) == identity(second)
    /** Include conservative alias keys without resolving the same provider again. */
    fun sharingKeys(uri: String, identity: String): Set<String> = setOf(identity)
    suspend fun inspect(file: AudioFileDeletionItem): AudioFileInspection
    suspend fun delete(file: AudioFileDeletionItem): AudioPlatformDeletion
    suspend fun grant(original: String, granted: String): Boolean
}
internal interface AudioDeletionStore {
    suspend fun books(): List<Book>
    suspend fun updateTracks(id: String, tracks: List<AudioTrack>)
    suspend fun <T> transaction(block: suspend () -> T): T
}

/** Only this explicit confirmed-plan boundary may delete imported originals. */
class AudioFileDeletionEngine internal constructor(private val store: AudioDeletionStore, private val files: AudioDeletionAccess, private val replacementUris: Map<String, String> = emptyMap()) {
    constructor(context: Context, library: LibraryRepository,
        protectedDelete: (suspend (AudioFileDeletionItem) -> Boolean)? = null,
        protectedExists: (suspend (AudioFileDeletionItem) -> Boolean)? = null,
        replacementUris: Map<String, String> = emptyMap()) : this(object : AudioDeletionStore {
        override suspend fun books() = library.dao.allBooks()
        override suspend fun updateTracks(id: String, tracks: List<AudioTrack>) = library.dao.updateTracks(id, tracks)
        override suspend fun <T> transaction(block: suspend () -> T): T = library.transaction(block)
    }, AndroidAudioDeletionAccess(context.applicationContext, protectedDelete, protectedExists), replacementUris)

    private fun identity(book: Book, track: AudioTrack): String = if (track.offlinePackage)
        "package:${book.acquisitionId ?: "unverified:${book.id}:${track.uri}"}" else files.identity(track.uri)

    private data class Snapshot(
        val selected: Map<String, List<Pair<Book, AudioTrack>>>,
        val unselectedKeys: Set<String>,
    )

    /** One canonicalization per library track, before any external deletion in this chunk. */
    private fun snapshot(books: List<Book>, selectedIds: Set<String>): Snapshot {
        val selected = mutableMapOf<String, MutableList<Pair<Book, AudioTrack>>>()
        val unselectedKeys = mutableSetOf<String>()
        books.forEach { book -> book.tracks.filterNot { it.uri.startsWith("missing:") }.forEach { track ->
            val key = identity(book, track)
            if (book.id in selectedIds) selected.getOrPut(key) { mutableListOf() }.add(book to track)
            else unselectedKeys += if (track.offlinePackage) setOf(key) else files.sharingKeys(track.uri, key)
        } }
        return Snapshot(selected, unselectedKeys)
    }

    private fun shared(file: AudioFileDeletionItem, snapshot: Snapshot): Boolean =
        (if (file.offlinePackage) setOf(file.identity) else files.sharingKeys(file.uri, file.identity))
            .any { it in snapshot.unselectedKeys }

    suspend fun preview(bookIds: Set<String>): AudioFileDeletionPlan = withContext(Dispatchers.IO) {
        val snapshot = snapshot(store.books(), bookIds)
        val items = snapshot.selected.map { (fileIdentity, refs) ->
            coroutineContext.ensureActive()
            val (book, track) = refs.first()
            val references = refs.groupBy { it.first.id }.mapValues { (_, values) -> values.map { it.second.uri }.toSet() }
            val item = AudioFileDeletionItem(track.uri, track.name + if (track.offlinePackage) " (offline package)" else "",
                refs.all { it.second.managed }, references.keys, AudioFileDeleteAccess.Unsupported, offlinePackage = track.offlinePackage,
                packageId = book.acquisitionId, identity = fileIdentity, references = references)
            if (shared(item, snapshot)) item.copy(access = AudioFileDeleteAccess.Shared, reason = "Also used by an unselected book; kept.")
            else {
                val inspected = try { files.inspect(item) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { AudioFileInspection(AudioFileDeleteAccess.Unsupported, reason = "This file could not be verified; kept.") }
                item.copy(access = inspected.access, stamp = inspected.stamp, name = inspected.name ?: item.name, reason = inspected.reason)
            }
        }
        AudioFileDeletionPlan(bookIds, items)
    }

    suspend fun grantRecoveryUri(originalUri: String, grantedUri: String): Boolean = withContext(Dispatchers.IO) { files.grant(originalUri, grantedUri) }

    suspend fun delete(plan: AudioFileDeletionPlan): AudioFileDeletionResult = withContext(Dispatchers.IO) {
        val outcomes = mutableListOf<AudioFileDeleteOutcome>()
        val caller = currentCoroutineContext()
        // Bound cancellation latency and database work for chapter sets. Each chunk reads the
        // library once and writes each affected book once; completed provider deletes commit
        // even if cancellation arrives while the provider is running.
        for (chunk in plan.files.chunked(16)) {
            caller.ensureActive()
            withContext(NonCancellable) { store.transaction {
                var current = store.books()
                // Build all provider-derived indexes before deleting anything. A lookup failure
                // cannot roll back reconciliation for an earlier successful file in this chunk.
                val snapshot = snapshot(current, plan.bookIds)
                val pending = mutableMapOf<String, List<AudioTrack>>()
                for (file in chunk) {
                    if (!caller.isActive) break
                    if (file.access !in setOf(AudioFileDeleteAccess.Ready, AudioFileDeleteAccess.Missing)) {
                        outcomes += AudioFileDeleteOutcome(file, when (file.access) { AudioFileDeleteAccess.Shared -> AudioFileDeleteStatus.Shared; AudioFileDeleteAccess.Unsupported -> AudioFileDeleteStatus.Failed; else -> AudioFileDeleteStatus.NeedsAccess }, file.reason)
                        continue
                    }
                    // Serialize the reference check, external deletion and reconciliation against library writers.
                    // A cancellation during provider IO cannot leave already-deleted files marked playable.
                    val result = run fileResult@ {
                        val changed = try { file.references.isEmpty() || file.bookIds != file.references.keys || file.references.values.none { file.uri in it } || file.references.any { (id, uris) ->
                            val book = current.firstOrNull { it.id == id }
                            val matching = book?.tracks?.filter { it.uri in uris }.orEmpty()
                            book == null || matching.map { it.uri }.toSet() != uris || matching.any { identity(book, it) != file.identity }
                        } } catch (_: Exception) {
                            return@fileResult AudioFileDeleteOutcome(file, AudioFileDeleteStatus.Failed, "File identity could not be verified; kept.")
                        }
                        if (changed || !plan.bookIds.containsAll(file.bookIds)) return@fileResult AudioFileDeleteOutcome(file, AudioFileDeleteStatus.Changed, "The selected book changed. Review its files again.")
                        if (shared(file, snapshot))
                            return@fileResult AudioFileDeleteOutcome(file, AudioFileDeleteStatus.Shared, "Now used by an unselected book; kept.")
                        val inspected = try { files.inspect(file) } catch (_: Exception) { return@fileResult AudioFileDeleteOutcome(file, AudioFileDeleteStatus.Failed, "File access could not be verified; kept.") }
                        if (inspected.access !in setOf(AudioFileDeleteAccess.Ready, AudioFileDeleteAccess.Missing)) return@fileResult AudioFileDeleteOutcome(file, AudioFileDeleteStatus.NeedsAccess, inspected.reason)
                        if (inspected.access != AudioFileDeleteAccess.Missing && (file.access == AudioFileDeleteAccess.Missing || inspected.stamp != file.stamp))
                            return@fileResult AudioFileDeleteOutcome(file, AudioFileDeleteStatus.Changed, "This file changed after review; kept.")
                        // Capture exact verified current aliases before deletion can revoke URI grants.
                        val affectedUris = snapshot.selected[file.identity].orEmpty().groupBy { it.first.id }
                            .mapValues { (_, refs) -> refs.map { it.second.uri }.toSet() }
                        val deletion = if (inspected.access == AudioFileDeleteAccess.Missing) AudioPlatformDeletion(true) else try { files.delete(file) }
                            catch (_: Exception) { AudioPlatformDeletion(false, message = "This file could not be deleted; kept.") }
                        if (!deletion.deleted) return@fileResult AudioFileDeleteOutcome(file, if (deletion.recovery != null) AudioFileDeleteStatus.NeedsAccess else AudioFileDeleteStatus.Failed, deletion.message, deletion.recovery)
                        // A document provider can revoke the URI or throw for a document it has just
                        // removed. Its exact-target successful delete is still an authoritative receipt.
                        // Without that receipt, an unreadable target must never be called deleted.
                        val after = try { files.inspect(file) } catch (_: Exception) {
                            if (!deletion.authoritativeReceipt) return@fileResult AudioFileDeleteOutcome(file, AudioFileDeleteStatus.Failed, "Deletion could not be verified. Review again before retrying.")
                            AudioFileInspection(AudioFileDeleteAccess.Missing)
                        }
                        val revokedAfterConfirmedDelete = deletion.authoritativeReceipt && after.stamp == null && after.name == null && after.access in setOf(AudioFileDeleteAccess.NeedsWriteAccess, AudioFileDeleteAccess.NeedsMediaStoreAccess)
                        if (after.access != AudioFileDeleteAccess.Missing && !revokedAfterConfirmedDelete) return@fileResult AudioFileDeleteOutcome(file, AudioFileDeleteStatus.Failed, "The provider still reports this file; kept.")
                        current.filter { it.id in plan.bookIds }.forEach { book ->
                            val tracks = book.tracks.map { track -> if (track.uri in affectedUris[book.id].orEmpty()) track.copy(uri = replacementUris[track.uri] ?: missingAudioUri(file.identity), managed = false, offlinePackage = false) else track }
                            if (tracks != book.tracks) {
                                pending[book.id] = tracks
                                current = current.map { if (it.id == book.id) it.copy(tracks = tracks) else it }
                            }
                        }
                        AudioFileDeleteOutcome(file, if (inspected.access == AudioFileDeleteAccess.Missing) AudioFileDeleteStatus.Missing else AudioFileDeleteStatus.Deleted)
                    }
                    outcomes += result
                }
                pending.forEach { (id, tracks) -> store.updateTracks(id, tracks) }
            } }
        }
        AudioFileDeletionResult(outcomes)
    }
}
internal fun missingAudioUri(identity: String): String = "missing://audio/deleted-" + MessageDigest.getInstance("SHA-256")
    .digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
