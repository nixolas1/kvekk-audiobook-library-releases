package app.mybooks.downloads

import app.mybooks.data.naturalOrder
import app.mybooks.downloads.torbox.TorBoxClient
import app.mybooks.downloads.torbox.TorBoxException
import app.mybooks.downloads.torbox.TorBoxStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Natural order of the full source path, so "Chapter 2" precedes "Chapter 10" and "Disc 1/..." precedes
 * "Disc 2/..." before any flattening to destination file names. File id/index is only a stable tie-break.
 */
internal fun sourcePathOrder(path: String): String = path.replace('\\', '/')
internal val choicePathOrder: Comparator<TorrentFileChoice> =
    Comparator<TorrentFileChoice> { a, b -> naturalOrder.compare(sourcePathOrder(a.name), sourcePathOrder(b.name)) }
        .thenBy { it.index }

/** The slice of the TorBox client the engine needs; lets tests run without network or secrets. */
internal interface TorBoxRemote {
    fun isAuthenticated(): Boolean
    suspend fun create(magnet: String): Long
    suspend fun status(id: Long): TorBoxStatus
    suspend fun downloadUrl(torrentId: Long, fileId: Int): String
}

internal fun TorBoxClient.asRemote(): TorBoxRemote = object : TorBoxRemote {
    override fun isAuthenticated() = this@asRemote.isAuthenticated()
    override suspend fun create(magnet: String) = this@asRemote.create(magnet)
    override suspend fun status(id: Long) = this@asRemote.status(id)
    override suspend fun downloadUrl(torrentId: Long, fileId: Int) = this@asRemote.downloadUrl(torrentId, fileId)
}

/**
 * Optional TorBox cloud transfer: the magnet is added to the user's TorBox account, and once TorBox has the
 * data only the selected audio files are fetched over HTTPS into private staging. Everything after that
 * (verified publish, library) is the coordinator's normal path.
 *
 * Safety rules:
 *  - The remote torrent id (not a secret) is stored atomically in `torbox.id` in the job's staging dir, so
 *    pause/resume and restarts reuse the same cloud torrent instead of creating another.
 *  - Signed download URLs and the API key are never stored or logged: a fresh URL is requested for every
 *    download attempt, and [HttpDownloader] keeps only validators next to the partial file.
 *  - Remote file names are never used as paths: staging names are derived from the file id.
 *  - Nothing here deletes anything in the user's TorBox account (the client has no delete call).
 */
internal open class TorBoxEngine(
    private val remote: TorBoxRemote,
    private val http: HttpDownloader,
    private val pause: suspend (ms: Long) -> Unit = { delay(it) },
    private val spaceReserve: Long = 64L * 1024 * 1024,
    private val validUrl: (String) -> Boolean = { UrlRules.httpsUrl(it) != null },
    private val maxMetadataPolls: Int = 40,
    private val maxReadyPolls: Int = 2_000,
) {
    /** Playable files found in the cloud torrent: [TorrentFileChoice.index] is the TorBox file id. */
    open suspend fun resolve(magnet: String, dir: File, onStatus: (String) -> Unit): List<TorrentFileChoice> {
        requireSignedIn()
        val id = remoteId(magnet, dir)
        var failures = 0
        for (attempt in 0 until maxMetadataPolls) {
            currentCoroutineContext().ensureActive()
            val st = try { statusOf(id, dir) } catch (e: TransferFailure) {
                if (!e.retryable || ++failures >= MAX_POLL_FAILURES) throw e
                pause(metadataDelay(attempt)); continue
            }
            failures = 0
            if (st.files.isNotEmpty()) {
                return st.files.map { TorrentFileChoice(it.id, it.name.take(250), it.sizeBytes) }.sortedWith(choicePathOrder)
            }
            onStatus("Waiting for TorBox to read the torrent")
            pause(metadataDelay(attempt))
        }
        throw TransferFailure("TorBox has not returned the file list yet. Tap resume to check again; the cloud torrent is kept.")
    }

    /**
     * Waits until TorBox has the data, then downloads the [selected] TorBox file ids. Returns staged files
     * only when every selected file is complete, size-checked and recognised as audio. Partial files stay
     * in [dir] for a later resume.
     */
    open suspend fun download(
        magnet: String, dir: File, expected: List<TorrentFileChoice>, selected: Set<Int>,
        onStatus: (String) -> Unit, onProgress: (done: Long, total: Long) -> Unit,
    ): List<StagedFile> {
        requireSignedIn()
        val wanted = expected.filter { it.index in selected && FileNames.isAudioName(it.name) }.sortedWith(choicePathOrder)
        if (wanted.isEmpty() || wanted.size != selected.size) throw TransferFailure("Select at least one audio file.")
        if (wanted.any { it.bytes <= 0 }) throw TransferFailure("TorBox reported an empty file, so nothing was downloaded.")
        val total = wanted.sumOf { it.bytes }
        val id = remoteId(magnet, dir)
        val st = awaitReady(id, dir, onStatus)
        val live = st.files.associateBy { it.id }
        for (w in wanted) {
            val f = live[w.index]
            if (f == null || f.sizeBytes != w.bytes || !FileNames.isAudioName(f.name)) {
                throw TransferFailure("The TorBox file list changed. Remove this download and add the book again.")
            }
        }
        val remaining = wanted.filter { !isComplete(stagedFile(dir, it.index), it.bytes) }.sumOf { it.bytes }
        if (dir.usableSpace < remaining + spaceReserve) {
            throw TransferFailure("Free more storage to download the selected files, then tap Resume. Downloaded data is kept.")
        }

        var finished = 0L
        val out = ArrayList<StagedFile>()
        onProgress(0, total)
        for (w in wanted) {
            currentCoroutineContext().ensureActive()
            val final = stagedFile(dir, w.index)
            if (isComplete(final, w.bytes)) {
                out += stagedEntry(final, w)
                finished += w.bytes; onProgress(finished, total); continue
            }
            onStatus("Downloading from TorBox (${out.size + 1} of ${wanted.size})")
            val base = finished
            val res = fetch(id, w, File(dir, "torbox-${w.index}.part")) { d, _ -> onProgress(base + d, total) }
            if (res.bytes != w.bytes) {
                res.file.delete(); File(res.file.path + ".meta").delete()
                throw TransferFailure("A TorBox file had an unexpected size. Tap resume to download it again.")
            }
            Files.move(res.file.toPath(), final.toPath(), StandardCopyOption.REPLACE_EXISTING)
            File(res.file.path + ".meta").delete()
            out += stagedEntry(final, w)
            finished += w.bytes; onProgress(finished, total)
        }
        return out
    }

    private suspend fun fetch(id: Long, w: TorrentFileChoice, part: File, onProgress: (Long, Long) -> Unit): HttpDownloader.Result {
        var refreshed = false
        while (true) {
            // A new signed URL per attempt; it lives only in this stack frame.
            val url = call { remote.downloadUrl(id, w.index) }
            if (!validUrl(url)) throw TransferFailure("TorBox returned an unusable download address.")
            try {
                return http.download(url, part, w.name.substringAfterLast('/'), onProgress)
            } catch (e: TransferFailure) {
                if (e.httpStatus != 401 && e.httpStatus != 403) throw e
                if (refreshed) {
                    throw TransferFailure("TorBox refused the download link. Tap resume to request a new one.", retryable = true)
                }
                refreshed = true
            }
        }
    }

    private suspend fun awaitReady(id: Long, dir: File, onStatus: (String) -> Unit): TorBoxStatus {
        var failures = 0
        for (attempt in 0 until maxReadyPolls) {
            currentCoroutineContext().ensureActive()
            val st = try { statusOf(id, dir) } catch (e: TransferFailure) {
                if (!e.retryable || ++failures >= MAX_POLL_FAILURES) throw e
                pause(readyDelay(attempt)); continue
            }
            failures = 0
            if (st.ready) return st
            val pct = if (st.totalBytes > 0) " · ${(st.downloadedBytes * 100 / st.totalBytes).coerceIn(0, 100)}%" else ""
            onStatus("TorBox is preparing your files$pct")
            pause(readyDelay(attempt))
        }
        throw TransferFailure("TorBox is still preparing this torrent. Tap resume later; the cloud copy is kept.")
    }

    /** If TorBox no longer has the torrent, forget its id so the next resume adds it again (once). */
    private suspend fun statusOf(id: Long, dir: File): TorBoxStatus = call {
        try { remote.status(id) } catch (e: TorBoxException.NotFound) {
            File(dir, ID_FILE).delete()
            throw TransferFailure("The torrent is no longer in your TorBox account. Tap resume to add it again.")
        }
    }

    private fun requireSignedIn() {
        if (!remote.isAuthenticated()) throw TransferFailure("Sign in to TorBox in Settings to use cloud downloads.")
    }

    /** The cloud torrent for this job: reused from `torbox.id` when present, otherwise created once. */
    private suspend fun remoteId(magnet: String, dir: File): Long {
        dir.mkdirs()
        val file = File(dir, ID_FILE)
        runCatching { file.readText().trim().toLong() }.getOrNull()?.takeIf { it > 0 }?.let { return it }
        val safeMagnet = TorrentNetworkPolicy.sanitizedMagnet(magnet)
            ?: throw TransferFailure("The magnet link is not valid.")
        val id = call { remote.create(safeMagnet) }
        if (id <= 0) throw TransferFailure("TorBox did not accept the torrent.")
        TorrentEngine.writeAtomically(file, id.toString().toByteArray())
        return id
    }

    private fun stagedFile(dir: File, fileId: Int) = File(dir, "torbox-$fileId.audio")

    /** A finished staged file only counts if its size matches TorBox's and its content is really audio. */
    private fun isComplete(f: File, bytes: Long) = f.isFile && f.length() == bytes && FileNames.sniff(f) != null

    private fun stagedEntry(f: File, w: TorrentFileChoice): StagedFile {
        val sniffed = FileNames.sniff(f) ?: throw TransferFailure("A TorBox download is not a recognised audio file.")
        var name = FileNames.sanitize(w.name.substringAfterLast('/').substringAfterLast('\\'))
        val ext = FileNames.extension(name)
        name = when {
            ext !in FileNames.audioExtensions -> "${name.trimEnd('.')}.${sniffed.extension}"
            FileNames.mimeForExtension(ext) != sniffed.mimeType -> "${name.substringBeforeLast('.')}.${sniffed.extension}"
            else -> name
        }
        return StagedFile(f.name, name, sniffed.mimeType, f.length())
    }

    /** Maps every client failure to a message that cannot carry URLs, tokens or response bodies. */
    private suspend fun <T> call(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: TransferFailure) {
        throw e
    } catch (e: TorBoxException) {
        val message = if (e is TorBoxException.Queued) {
            "TorBox queued this torrent because no download slot is free. Tap resume later."
        } else redact(e.message)
        throw TransferFailure(message, retryable = e.isTransient())
    } catch (e: IOException) {
        throw TransferFailure("Could not reach TorBox. Check the network connection and tap resume.", retryable = true)
    } catch (e: Exception) {
        throw TransferFailure("TorBox returned an unexpected response.")
    }

    private fun TorBoxException.isTransient() = this is TorBoxException.Network || this is TorBoxException.Server ||
        this is TorBoxException.RateLimited || this is TorBoxException.InvalidResponse

    private fun metadataDelay(attempt: Int) = (2_000L + attempt * 1_000L).coerceAtMost(10_000L)
    private fun readyDelay(attempt: Int) = (5_000L + attempt * 5_000L).coerceAtMost(30_000L)

    companion object {
        const val ID_FILE = "torbox.id"
        private const val MAX_POLL_FAILURES = 3

        /** Shown to the user: cancelling or discarding locally leaves the TorBox cloud copy alone. */
        const val CANCEL_NOTICE = "Cancelling only stops the download here. The copy in your TorBox account is not deleted."

        private val urlLike = Regex("(?i)(https?://|[a-z0-9_-]{24,})\\S*")

        internal fun redact(message: String?): String {
            val m = message?.replace(urlLike, "[hidden]")?.trim().orEmpty().take(200)
            return m.ifEmpty { "TorBox could not complete the request." }
        }
    }
}
