package app.mybooks.downloads

/** A transfer snapshots this choice so retry never changes its authorization route. */
@kotlinx.serialization.Serializable
enum class LibbyDownloadMethod(val label: String) { NATIVE("Native"), WEB("Web");
    companion object { fun fromSaved(value: String?) = entries.firstOrNull { it.name == value } ?: NATIVE }
}

/**
 * [HTTP_SET] is an ordered set of HTTPS audio files (chapters) of one book. Its job source is an opaque
 * `sourceId:bookId` reference; the file URLs are re-resolved from the source on every run and never stored.
 */
enum class TransferKind { HTTP, TORRENT, TORBOX, HLS, DASH, AAXC, HTTP_SET, LIBBY, OFFLINE_DRM, UPLOAD, SOULSEEK }

/**
 * Short-lived source result; never put URLs or keys into the public/durable job model.
 * AAXC carries a 32-hex [keyHex] and [ivHex] and no [activationBytes]; classic AAX carries 8-hex [activationBytes]
 * and empty key/IV. The two forms are mutually exclusive.
 */
class ProtectedAudioInput(val url: String, val keyHex: String, val ivHex: String, val activationBytes: String? = null) {
    override fun toString() = "ProtectedAudioInput(redacted)"
}

/** Short-lived chapter file from a source; URLs may be signed, so they never enter the durable job model. */
class HttpFileInput(val url: String, val name: String, val expectedBytes: Long? = null, val sha256: String? = null, val sequence: Int? = null, val transport: ScopedHttpTransport? = null, val stableIdentity: String? = null) {
    override fun toString() = "HttpFileInput(redacted)"
}

/**
 * A finished, playable asset handed to the library. [offlinePackage] marks app-private stream or protected packages;
 * their owning backend supplies playback and removal. They are not ordinary files in the user's folder.
 */
data class DownloadedAudio(
    val uri: String,
    val name: String,
    val mimeType: String = "audio/mp4",
    val offlinePackage: Boolean = false,
    val durationMs: Long = 0,
    val sizeBytes: Long = 0,
    val chapters: List<app.mybooks.playback.RawChapter> = emptyList(),
)

/** Optional app-private protected backend. Null means unsupported; failures must never trigger fallback. */
interface NativeProtectedAudioEngine {
    suspend fun tryDownload(id: String, locator: String, title: String,
        onStatus: (String, String?) -> Unit, onProgress: (Long, Long) -> Unit): DownloadedAudio?
    suspend fun remove(id: String)
}

/** Flavor-isolated Audible AAXC/AAX decryption and M4B conversion boundary. */
internal interface AudibleDecryptEngine {
    fun hasPending(id: String, directory: java.io.File): Boolean

    /**
     * Downloads and converts. After the encrypted file is complete, [onPlayableReady] receives it as an app-private
     * `audible-encrypted:` asset as soon as it can be played in place, before the conversion runs; the result is the
     * converted M4B. [onPlayableReady] is idempotent for the receiver and may run again on every resumed run.
     */
    suspend fun download(
        id: String,
        locator: String,
        title: String,
        directory: java.io.File,
        onStatus: (String, String?) -> Unit,
        onProgress: (Long, Long) -> Unit,
        onPreparation: (AudioPreparationProgress) -> Unit = {},
        onPlayableReady: suspend (DownloadedAudio) -> Unit = {},
    ): StagedFile
    fun forget(id: String)
    /** The finished download as the player can read it in place, or null while only FFmpeg can decrypt it. */
    fun playableSource(id: String, directory: java.io.File): app.mybooks.playback.EncryptedAudioSource? = null
}

data class TorrentFileChoice(val index: Int, val name: String, val bytes: Long)

/**
 * UI-facing job. [state] is one of [TransferStates]. [error] carries the failure reason for
 * `failed`, and an explanation for `paused` / `needs-storage-access` when the app paused the job itself.
 */
enum class TransferErrorCode { LIBBY_AUTHORIZATION_DENIED }

data class TransferJob(
    val id: String,
    val title: String,
    val source: String,
    val kind: TransferKind,
    val state: String,
    val progress: Float = 0f,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
    val error: String? = null,
    val files: List<TorrentFileChoice> = emptyList(),
    /** Short sub-state text such as "Waiting for peers" or "Retrying after network error". */
    val detail: String? = null,
    /** True for HLS/DASH jobs: result is an app-private offline package, not a folder file. */
    val offlinePackage: Boolean = false,
    val selectedFiles: Set<Int>? = null,
    /** Progress and ETA refer to the current step, not the whole download-to-library journey. */
    val progressKnown: Boolean = totalBytes > 0 || progress > 0f,
    val estimatedRemainingSeconds: Long? = null,
    /** Audible preparation pass; null before preparation and after saving starts. */
    val preparationStep: String? = null,
    val estimatedTotalRemainingSeconds: Long? = null,
    val errorCode: TransferErrorCode? = null,
    val originSourceId: String? = null,
    val libbyDownloadMethod: LibbyDownloadMethod = LibbyDownloadMethod.NATIVE,
    /** Browser authorization is needed only before audio has been staged, never to retry publication. */
    val needsLibbyWebPreparation: Boolean = false,
)

object TransferStates {
    const val WAITING_LIBBY = "waiting-libby" // user-visible official browser preparation; no worker runs
    const val QUEUED = "queued"
    const val RESOLVING = "resolving" // torrent / TorBox: fetching metadata
    const val SELECTING_FILES = "selecting-files" // torrent / TorBox: waiting for UI choice; no data is fetched
    const val DOWNLOADING = "downloading"
    const val PROCESSING = "processing" // validating the downloaded data
    const val PUBLISHING = "publishing" // copying into the chosen folder
    const val PAUSED = "paused"
    const val NEEDS_STORAGE = "needs-storage-access"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled" // kept for this process only
    const val READY = "ready"

    val active = setOf(RESOLVING, DOWNLOADING, PROCESSING, PUBLISHING)
    val terminal = setOf(FAILED, CANCELLED, READY)
}
