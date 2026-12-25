package app.mybooks.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * `audible-encrypted:<jobId>`: a finished Audible AAXC download that plays at once from app-private staging while FFmpeg
 * converts it in the background. The URI is opaque everywhere (library, backups, logs); only the player resolves it, reading
 * the job's key from the SecretStore into memory for the life of one open handle.
 */
internal object AudibleEncryptedPlayback {
    const val SCHEME = "audible-encrypted"
    internal const val DEFAULT_READER_CLOSE_TIMEOUT_MS = 5_000L
    internal const val DEFAULT_EVENT_TIMEOUT_MS = 5_000L
    private const val MAX_CACHED_LAYOUTS = 32
    private const val MAX_REVOKED_IDS = 1024
    private val JOB_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val HEX_16 = Regex("[0-9a-fA-F]{32}")

    sealed interface Event {
        /** The library replaced the temporary track of [jobId] with the converted audio of [bookId]. */
        data class Converted(val jobId: String, val bookId: String) : Event
        /** The encrypted staging of [jobId] is about to be deleted: stop playing it and drop dangling references. */
        data class Revoked(val jobId: String, val clearLibraryTracks: Boolean = true) : Event
    }

    fun uri(jobId: String) = "$SCHEME:$jobId"
    fun jobId(uri: String): String? = uri.takeIf { it.startsWith("$SCHEME:") }?.substringAfter(':')?.takeIf(JOB_ID::matches)
    fun owns(uri: String) = jobId(uri) != null

    /** Cast receivers cannot open this app-private scheme, so they get neither the item nor a handover. */
    fun canCastUri(uri: String, hasDrm: Boolean = false): Boolean = !owns(uri) && canCastAudioUri(uri, hasDrm)
    fun canCast(item: MediaItem): Boolean = canCastUri(ProtectedOfflinePlayback.originalUri(item).orEmpty(), item.localConfiguration?.drmConfiguration != null)

    // ---- process-wide listeners: the player swaps or stops, the library drops revoked tracks ----

    private val listeners = CopyOnWriteArrayList<suspend (Event) -> Unit>()
    fun addListener(listener: suspend (Event) -> Unit) { listeners += listener }
    fun removeListener(listener: suspend (Event) -> Unit) { listeners -= listener }

    /**
     * Delivers [event] to every registered listener and awaits completion (bounded by [timeoutMs] so a stuck
     * listener never wedges a caller).
     */
    suspend fun publishAndAwait(event: Event, timeoutMs: Long = DEFAULT_EVENT_TIMEOUT_MS): Boolean {
        val current = listeners.toList()
        if (current.isEmpty()) return true
        return withTimeoutOrNull(timeoutMs) {
            current.forEach { listener ->
                try { listener(event) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { }
            }
            true
        } ?: false
    }

    // ---- revocation and open reader handles, so staging is never deleted under an active player ----

    private val stateLock = Any()
    private val readers = HashMap<String, MutableStateFlow<Int>>()
    private val revoked = LinkedHashSet<String>()
    private val deferredCleanup = HashMap<String, () -> Unit>()

    fun isRevoked(jobId: String): Boolean = synchronized(stateLock) { jobId in revoked }

    /**
     * Immediately blocks any new [AudibleEncryptedDataSource.open] for [jobId] and evicts cached layout metadata.
     * Existing open readers are allowed to finish and close cleanly.
     */
    fun revoke(jobId: String) {
        synchronized(stateLock) {
            revoked.remove(jobId)
            revoked.add(jobId)
            if (revoked.size > MAX_REVOKED_IDS) {
                val iter = revoked.iterator()
                while (revoked.size > MAX_REVOKED_IDS && iter.hasNext()) {
                    val oldest = iter.next()
                    if (oldest != jobId && oldest !in readers && oldest !in deferredCleanup) iter.remove()
                }
            }
            if (readers[jobId]?.value == 0) readers.remove(jobId)
        }
        evictLayout(jobId)
    }

    /** Atomically checks that [jobId] is not revoked and increments its open reader count. */
    fun tryOpenReader(jobId: String): Boolean = synchronized(stateLock) {
        if (jobId in revoked) return false
        val flow = readers.getOrPut(jobId) { MutableStateFlow(0) }
        flow.value = flow.value + 1
        true
    }

    fun readerOpened(jobId: String) {
        synchronized(stateLock) {
            val flow = readers.getOrPut(jobId) { MutableStateFlow(0) }
            flow.value = flow.value + 1
        }
    }

    fun readerClosed(jobId: String) {
        val pending: (() -> Unit)? = synchronized(stateLock) {
            val flow = readers[jobId] ?: return
            val remaining = (flow.value - 1).coerceAtLeast(0)
            flow.value = remaining
            if (remaining == 0) {
                readers.remove(jobId)
                deferredCleanup.remove(jobId)
            } else null
        }
        if (pending != null) runCatching { pending() }
    }

    /**
     * Waits up to [timeoutMs] until no player reads this job's encrypted file. Returns true when all readers
     * are closed, or false if a reader is still open past [timeoutMs].
     */
    suspend fun awaitReadersClosed(jobId: String, timeoutMs: Long = DEFAULT_READER_CLOSE_TIMEOUT_MS): Boolean {
        val flow = synchronized(stateLock) { readers[jobId]?.takeIf { it.value > 0 } } ?: return true
        return withTimeoutOrNull(timeoutMs) {
            flow.first { it == 0 }
            true
        } ?: false
    }

    /**
     * Runs [cleanup] immediately if no reader is open for [jobId] (returning true); otherwise defers [cleanup]
     * to run when the last open reader closes (returning false) so staging is never deleted under an active reader.
     */
    fun runWhenReadersClosed(jobId: String, cleanup: () -> Unit): Boolean {
        val runNow = synchronized(stateLock) {
            val active = readers[jobId]?.value ?: 0
            if (active <= 0) {
                readers.remove(jobId)
                deferredCleanup.remove(jobId)
                true
            } else {
                val previous = deferredCleanup[jobId]
                deferredCleanup[jobId] = if (previous == null) cleanup else { { runCatching(previous); cleanup() } }
                false
            }
        }
        if (runNow) cleanup()
        return runNow
    }

    // ---- fast structural inspection, cached per unchanged file ----

    private class Cached(val length: Long, val modified: Long, val layout: AaxcLayout)
    private val layouts = ConcurrentHashMap<String, Cached>()
    private val jobPaths = ConcurrentHashMap<String, MutableSet<String>>()

    private fun evictLayout(jobId: String) {
        jobPaths.remove(jobId)?.forEach(layouts::remove)
        layouts.keys.removeIf { path -> File(path).parentFile?.name == jobId }
    }

    internal fun hasCachedLayout(file: File): Boolean = layouts.containsKey(file.absolutePath)
    internal fun hasReaderTracking(jobId: String): Boolean = synchronized(stateLock) { jobId in readers }

    /**
     * Null unless [file] is an AAXC container the in-place decryptor understands (one AAC track, ascending sample table).
     * Classic AAX (activation bytes) and exotic layouts deliberately return null so they keep the convert-first path.
     */
    fun inspect(file: File, keyHex: String, ivHex: String, jobId: String? = null): EncryptedAudioSource? {
        if (jobId != null && isRevoked(jobId)) return null
        val key = hex16(keyHex) ?: return null
        val iv = hex16(ivHex) ?: return null
        if (!file.isFile) return null
        val layout = layout(file, jobId) ?: return null
        return EncryptedAudioSource(file, key, iv, layout)
    }

    private fun layout(file: File, jobId: String?): AaxcLayout? {
        val path = file.absolutePath
        val length = file.length()
        val modified = file.lastModified()
        layouts[path]?.takeIf { it.length == length && it.modified == modified }?.let {
            if (jobId != null) jobPaths.computeIfAbsent(jobId) { ConcurrentHashMap.newKeySet() }.add(path)
            return it.layout
        }
        return try {
            AaxcMp4.parse(file).also {
                if (layouts.size >= MAX_CACHED_LAYOUTS) layouts.clear()
                layouts[path] = Cached(length, modified, it)
                if (jobId != null) jobPaths.computeIfAbsent(jobId) { ConcurrentHashMap.newKeySet() }.add(path)
            }
        } catch (_: Exception) { null }
    }

    private fun hex16(hex: String): ByteArray? = hex.takeIf(HEX_16::matches)
        ?.let { ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() } }
}

/** Serves `audible-encrypted:<jobId>` to the player; resolution happens here and nowhere else. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AudibleEncryptedDataSource(private val resolve: (String) -> EncryptedAudioSource?) : DataSource {
    private val listeners = CopyOnWriteArrayList<TransferListener>()
    private var reader: AaxcDecryptingReader? = null
    private var jobId: String? = null
    private var uri: Uri? = null
    private var spec: DataSpec? = null

    override fun addTransferListener(listener: TransferListener) { listeners += listener }

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        val length = openUri(dataSpec.uri.toString(), dataSpec.position, dataSpec.length)
        uri = dataSpec.uri; spec = dataSpec
        listeners.forEach { it.onTransferStart(this, dataSpec, /* isNetwork= */ false) }
        return length
    }

    @Throws(IOException::class)
    internal fun openUri(uriString: String, position: Long = 0L, length: Long = androidx.media3.common.C.LENGTH_UNSET.toLong()): Long {
        check(reader == null) { "Audio source is already open" }
        val id = AudibleEncryptedPlayback.jobId(uriString)
            ?: throw DataSourceException(IOException("Unknown encrypted audio reference"), PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        if (AudibleEncryptedPlayback.isRevoked(id)) {
            throw DataSourceException(IOException("This download is no longer playable in place"), PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        }
        val source = try { resolve(id) } catch (e: Exception) { throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_UNSPECIFIED) }
            ?: throw DataSourceException(IOException("This download is no longer playable in place"), PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        if (!AudibleEncryptedPlayback.tryOpenReader(id)) {
            throw DataSourceException(IOException("This download is no longer playable in place"), PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        }
        val opened = try { AaxcDecryptingReader(source) } catch (e: Exception) {
            AudibleEncryptedPlayback.readerClosed(id)
            throw if (e is IOException) e else DataSourceException(e, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        }
        val readLength = try { opened.open(position, length) } catch (e: IOException) {
            opened.close()
            AudibleEncryptedPlayback.readerClosed(id)
            throw e
        }
        reader = opened; jobId = id
        return readLength
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        reader?.read(buffer, offset, length) ?: androidx.media3.common.C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = uri

    override fun close() {
        val current = reader ?: return
        val openedSpec = spec
        reader = null; spec = null
        try { current.close() } finally {
            jobId?.let(AudibleEncryptedPlayback::readerClosed)
            jobId = null
            openedSpec?.let { listeners.forEach { listener -> listener.onTransferEnd(this, it, false) } }
        }
    }
}
