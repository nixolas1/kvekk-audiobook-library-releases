package app.mybooks.sources.audiobookshelf

import android.content.Context
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable data class AudiobookshelfConnection(val id: String = UUID.randomUUID().toString(), val endpoint: String,
    val accountId: String, val username: String, val libraryId: String? = null, val libraryName: String? = null,
    val connected: Boolean = true, val allowLanHttp: Boolean = false)
@Serializable data class AudiobookshelfMapping(val connectionId: String, val accountId: String, val libraryId: String,
    val itemId: String, val bookId: String, val mediaRevision: String, val durationsMs: List<Long>)
@Serializable data class AudiobookshelfPosition(val positionMs: Long, val finished: Boolean, val updatedAt: Long? = null)
@Serializable data class AudiobookshelfPending(val bookId: String, val sequence: Long, val position: AudiobookshelfPosition,
    val baseline: AudiobookshelfPosition?, val mediaRevision: String, val conflict: AudiobookshelfPosition? = null,
    val uncertain: Boolean = false, val intent: String = "listening", val listenedMs: Long = 0, val sessionId: String = UUID.randomUUID().toString(), val startedAt: Long = System.currentTimeMillis(), val updatedAt: Long = startedAt, val startPositionMs: Long? = null)
@Serializable data class AudiobookshelfUploadReceipt(val connectionId: String, val accountId: String, val libraryId: String, val bookId: String, val title: String, val status: String, val createdAt: Long = System.currentTimeMillis(), val itemId: String? = null, val cleanupStatus: String? = null, val cleanupMessage: String? = null)
@Serializable data class AudiobookshelfUploadJob(val id: String = UUID.randomUUID().toString(), val connectionId: String, val accountId: String, val libraryId: String, val libraryName: String, val folderId: String, val book: app.mybooks.data.Book, val deleteLocalAfterUpload: Boolean = false)
@Serializable data class AudiobookshelfState(val connection: AudiobookshelfConnection? = null,
    val mappings: List<AudiobookshelfMapping> = emptyList(), val pending: List<AudiobookshelfPending> = emptyList(),
    val baselines: Map<String, AudiobookshelfPosition> = emptyMap(), val sequence: Long = 0, val uploads: List<AudiobookshelfUploadReceipt> = emptyList(), val knownConnections: List<AudiobookshelfConnection> = emptyList(), val uploadJobs: List<AudiobookshelfUploadJob> = emptyList())

/** One atomic envelope keeps identity, conflict decisions and outbox sequencing consistent across restarts.
 * Outside portable backups; credentials have their own encrypted AndroidSecretStore envelope. */
class AudiobookshelfStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "audiobookshelf-state.json"))
    private val deviceFile = AtomicFile(File(context.noBackupFilesDir, "audiobookshelf-device-id"))
    @Volatile var recoveryNotice: String? = null
        private set
    private var recoveryBlocked = false
    fun deviceId(): String = synchronized(STATE_LOCK) {
        if (deviceFile.baseFile.exists() || File(deviceFile.baseFile.path + ".bak").exists()) {
            try {
                val saved = deviceFile.openRead().bufferedReader().use { it.readText() }.trim()
                return@synchronized UUID.fromString(saved).toString()
            } catch (_: Exception) {
                if (!quarantine(deviceFile)) { recoveryBlocked = true; return@synchronized UUID.randomUUID().toString() }
            }
        }
        val id = UUID.randomUUID().toString()
        val output = deviceFile.startWrite()
        try { output.write(id.toByteArray()); deviceFile.finishWrite(output) }
        catch (error: Exception) { deviceFile.failWrite(output); throw error }
        id
    }
    companion object { private val STATE_LOCK = Any() }
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun read(): AudiobookshelfState = synchronized(STATE_LOCK) {
        if (recoveryBlocked) return@synchronized AudiobookshelfState()
        if (recoveryNotice == null && file.baseFile.parentFile?.listFiles()?.any { it.name.startsWith("audiobookshelf-state.json.corrupt-") || it.name.startsWith("audiobookshelf-device-id.corrupt-") } == true)
            recoveryNotice = "Damaged Audiobookshelf data was preserved for recovery. Your local books are unchanged; reconnect if needed."
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return@synchronized AudiobookshelfState()
        try { json.decodeFromString<AudiobookshelfState>(file.openRead().bufferedReader().use { it.readText() }) }
        catch (_: Exception) {
            if (!quarantine(file)) recoveryBlocked = true
            AudiobookshelfState() // Disable only this provider; the library and original state bytes survive.
        }
    }
    private fun quarantine(source: AtomicFile): Boolean {
        recoveryNotice = "Damaged Audiobookshelf data was preserved for recovery. Your local books are unchanged; reconnect if needed."
        val original = source.baseFile
        if (!original.exists()) return false
        val saved = File(original.parentFile, original.name + ".corrupt-" + UUID.randomUUID())
        return original.renameTo(saved)
    }
    /** Persists [next] as the complete state. Callers hold the authoritative in-memory copy. */
    fun write(next: AudiobookshelfState) = synchronized(STATE_LOCK) {
        check(!recoveryBlocked) { "Audiobookshelf data could not be preserved for recovery. Local books remain available." }
        val output = file.startWrite()
        try { output.write(json.encodeToString(next).toByteArray()); file.finishWrite(output) }
        catch (error: Exception) { file.failWrite(output); throw error }
    }
}
