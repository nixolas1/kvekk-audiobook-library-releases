package app.mybooks.downloads

import android.content.Context
import android.net.Uri
import android.util.Log
import app.mybooks.DistributionChannel
import app.mybooks.data.naturalOrder
import app.mybooks.downloads.torbox.TorBoxClient
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import app.mybooks.playback.AudibleEncryptedPlayback
import app.mybooks.playback.AudibleEncryptedDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One durable queue for resumable HTTP files, native torrents (libtorrent4j),
 * HLS/DASH offline packages (Media3), and Audible downloads with on-device conversion.
 *
 * Ordinary audio ends up as files in the user's folder (staged privately, then copied and verified).
 * HLS/DASH ends up as an app-private offline package, reported with `offlinePackage = true`.
 *
 * Threading: public functions are cheap and callable from any thread. Job state lives in [records]
 * behind [lock]; disk writes and worker coroutines run on [scope] (IO).
 */
class DownloadCoordinator internal constructor(
    private val destination: () -> String?,
    private val onComplete: suspend (job: TransferJob, assets: List<DownloadedAudio>) -> Unit,
    private val root: File,
    private val publisher: AssetPublisher,
    private val http: HttpDownloader,
    private val validate: (String, TransferKind) -> String?,
    private val startService: () -> Unit,
    private val torrentFactory: () -> TorrentEngine,
    private val streamFactory: () -> StreamEngine,
    private val protectedAudioFactory: (() -> AudibleDecryptEngine)? = null,
    private val nativeAudioFactory: (() -> NativeProtectedAudioEngine)? = null,
    private val torBoxFactory: (() -> TorBoxEngine)? = null,
    private val httpFilesResolver: (suspend (String) -> List<HttpFileInput>)? = null,
    private val httpSetFactory: () -> HttpSetEngine = { HttpSetEngine(http) },
    private val networkPolicy: DownloadNetworkPolicy? = null,
    private val uploadRunner: (suspend (String, (Int, Long, Long) -> Unit) -> Unit)? = null,
    private val libbyFactory: (() -> app.mybooks.sources.libby.LibbyClient)? = null,
    private val libbySingleM4b: () -> Boolean = { false },
    private val libbyDownloadMethod: () -> LibbyDownloadMethod = { LibbyDownloadMethod.NATIVE },
    private val nativeOfflineDownload: (suspend (String, String, String, (String, String?) -> Unit, (Long, Long) -> Unit) -> DownloadedAudio)? = null,
    private val nativeOfflineRemove: (suspend (String) -> Boolean)? = null,
    private val soulseekFactory: (() -> app.mybooks.sources.soulseek.SoulseekDownloadEngine)? = null,
) {
    constructor(
        context: Context,
        destination: () -> Uri?,
        protectedAudioResolver: (suspend (String) -> ProtectedAudioInput)? = null,
        torBoxClient: TorBoxClient? = null,
        httpFilesResolver: (suspend (String) -> List<HttpFileInput>)? = null,
        nativeAudio: NativeProtectedAudioEngine? = null,
        uploadRunner: (suspend (String, (Int, Long, Long) -> Unit) -> Unit)? = null,
        libbyClient: app.mybooks.sources.libby.LibbyClient? = null,
        libbySingleM4b: () -> Boolean = { false },
        libbyDownloadMethod: () -> LibbyDownloadMethod = { LibbyDownloadMethod.NATIVE },
        nativeOfflineDownload: (suspend (String, String, String, (String, String?) -> Unit, (Long, Long) -> Unit) -> DownloadedAudio)? = null,
        nativeOfflineRemove: (suspend (String) -> Boolean)? = null,
        soulseekEngine: app.mybooks.sources.soulseek.SoulseekDownloadEngine? = null,
        onComplete: suspend (job: TransferJob, assets: List<DownloadedAudio>) -> Unit,
    ) : this(
        destination = { destination()?.toString() },
        onComplete = onComplete,
        root = File(context.applicationContext.filesDir, "transfers"),
        publisher = SafPublisher(context.applicationContext),
        http = HttpDownloader(),
        validate = UrlRules::problem,
        startService = { TransferService.start(context.applicationContext) },
        torrentFactory = { TorrentEngine() },
        streamFactory = { StreamEngine(context.applicationContext, File(context.applicationContext.noBackupFilesDir, "transfers")) },
        protectedAudioFactory = protectedAudioResolver?.let { resolver ->
            if (DistributionChannel.allowsAudibleDecrypt) {
                { DistributionChannel.createAudibleDecryptEngine(context.applicationContext, resolver)!! }
            } else null
        },
        nativeAudioFactory = nativeAudio?.let { backend -> { backend } },
        torBoxFactory = torBoxClient?.let { client -> { TorBoxEngine(client.asRemote(), HttpDownloader()) } },
        httpFilesResolver = httpFilesResolver,
        networkPolicy = DownloadNetworkPolicy.get(context),
        uploadRunner = uploadRunner,
        libbyFactory = { libbyClient ?: app.mybooks.sources.libby.LibbyClient(context.applicationContext) },
        libbySingleM4b = libbySingleM4b, libbyDownloadMethod = libbyDownloadMethod,
        nativeOfflineDownload = nativeOfflineDownload,
        nativeOfflineRemove = nativeOfflineRemove,
        soulseekFactory = soulseekEngine?.let { engine -> { engine } },
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val control = Dispatchers.IO.limitedParallelism(1)
    private val lock = Any()
    private val records = LinkedHashMap<String, JobRecord>()
    private val workers = HashMap<String, Job>()
    private val stopIntent = HashMap<String, String>()
    /** AAXC jobs whose finished encrypted file the library already plays while conversion runs. Runtime only. */
    private val attached = HashSet<String>()
    private val pipelineTiming = PipelineTiming(File(root, "pipeline-timing.json"))
    private val store = JobStore(File(root, "jobs-v${JobStore.SCHEMA}.json"))
    private val saveQueued = AtomicBoolean(false)
    private val _jobs = MutableStateFlow<List<TransferJob>>(emptyList())
    @Volatile private var closed = false
    @Volatile private var lastPublish = 0L
    @Volatile private var lastPersist = 0L
    private var unregisterPolicy: (() -> Unit)? = null

    private val torrentLazy = lazy {
        runCatching(torrentFactory).getOrElse { throw TransferFailure("Torrent downloads are unavailable on this device.", cause = it) }
    }
    private val torrents get() = torrentLazy.value
    private val streams by lazy { runCatching(streamFactory).getOrElse { throw TransferFailure("Streaming downloads are unavailable on this device.", cause = it) } }
    private val torBox by lazy { torBoxFactory?.invoke() ?: throw TransferFailure("TorBox is not set up. Sign in to TorBox in Settings, then tap resume.") }
    private val nativeAudio by lazy { nativeAudioFactory?.invoke() }
    private val protectedAudioOrNull: AudibleDecryptEngine? by lazy { protectedAudioFactory?.invoke() }
    private val soulseek by lazy { soulseekFactory?.invoke() ?: throw TransferFailure("Soulseek downloads are unavailable.") }

    val jobs: StateFlow<List<TransferJob>> = _jobs.asStateFlow()
    private val _activeCount = MutableStateFlow(0)
    /** Count of non-terminal jobs; unlike [jobs] it does not re-emit on every progress publish. */
    val activeCount: StateFlow<Int> = _activeCount.asStateFlow()

    init {
        root.mkdirs()
        val loaded = runCatching { store.load() }.getOrDefault(emptyList())
        synchronized(lock) {
            for (r in loaded.sortedBy { it.createdAt }) {
                // Nothing may run after a restart until the user asks: interrupted work becomes paused.
                if (r.state in TransferStates.active || r.state == TransferStates.QUEUED) {
                    r.state = TransferStates.PAUSED
                    r.detail = "Interrupted when the app stopped"
                } else if (r.state == TransferStates.SELECTING_FILES && autoSelectSingle(r)) {
                    // A lone audio file needs no choice; wait for the user's resume like any other restored job.
                    r.state = TransferStates.PAUSED
                    r.detail = "Ready to download"
                }
                records[r.id] = r
            }
        }
        if (loaded.isNotEmpty()) pruneOrphanDirs()
        publish()
        unregisterPolicy = networkPolicy?.addListener { scope.launch(control) { enforceNetworkPolicy() } }
    }

    // ---- public API -------------------------------------------------------------------------

    fun enqueue(title: String, source: String, kind: TransferKind, originSourceId: String? = null): String {
        val cleanSource = if (kind == TransferKind.TORRENT || kind == TransferKind.TORBOX) {
            TorrentNetworkPolicy.sanitizedMagnet(source.trim()) ?: throw TransferFailure("The magnet link is not valid.")
        } else source.trim()
        var startNow = false
        val id: String
        synchronized(lock) {
            val dup = records.values.firstOrNull {
                (it.source == cleanSource || kind == TransferKind.AAXC && app.mybooks.sources.audible.AudibleAudioChoice.sameRecording(it.source, cleanSource)) && it.kind == kind && (it.state !in TransferStates.terminal || kind == TransferKind.LIBBY && it.state == TransferStates.FAILED && it.phase == JobRecord.PHASE_DOWNLOAD)
            }
            if (dup != null) {
                val requested = app.mybooks.sources.audible.AudibleAudioChoice.parse(cleanSource)
                val existing = app.mybooks.sources.audible.AudibleAudioChoice.parse(dup.source)
                if (kind == TransferKind.AAXC && requested?.enhanced != null && requested.enhanced != existing?.enhanced) {
                    throw TransferFailure("Another audio format is already queued. Open Downloads to finish or cancel it before choosing a different format.")
                }
                id = dup.id
                if (dup.state == TransferStates.PAUSED || dup.kind == TransferKind.LIBBY && dup.phase == JobRecord.PHASE_DOWNLOAD &&
                    dup.state in setOf(TransferStates.WAITING_LIBBY, TransferStates.FAILED)) { markQueued(dup); startNow = dup.state == TransferStates.QUEUED }
            } else {
                id = UUID.randomUUID().toString()
                val rec = JobRecord(id, title.trim().take(200).ifEmpty { "Audiobook" }, cleanSource, kind, System.currentTimeMillis())
                rec.originSourceId = originSourceId
                if (kind == TransferKind.LIBBY) { rec.libbySingleM4b = libbySingleM4b(); rec.libbyDownloadMethod = libbyDownloadMethod() }
                rec.bookDir = FileNames.sanitize(rec.title)
                val problem = validate(cleanSource, kind)
                if (problem == null) { markQueued(rec); startNow = rec.state == TransferStates.QUEUED }
                else { rec.state = TransferStates.FAILED; rec.error = problem }
                records[id] = rec
            }
        }
        afterUserChange(startNow)
        return id
    }

    fun pause(id: String) {
        synchronized(lock) {
            val r = records[id] ?: return
            when (r.state) {
                TransferStates.QUEUED -> { r.state = TransferStates.PAUSED; r.detail = null }
                in TransferStates.active -> {
                    if (r.phase == JobRecord.PHASE_LIBRARY) return
                    stopIntent[id] = PAUSE; workers[id]?.cancel()
                }
                else -> return
            }
        }
        publish(); persistSoon()
    }

    fun resume(id: String) {
        var start = false
        synchronized(lock) {
            val r = records[id] ?: return
            if (r.state !in RESUMABLE && r.state != TransferStates.WAITING_LIBBY) return
            markQueued(r); start = r.state == TransferStates.QUEUED
        }
        afterUserChange(start)
    }

    /** Includes stop intent because cancellation can precede the public CANCELLED snapshot. */
    fun canPrepareLibbyWebDownload(id: String, source: String): Boolean = synchronized(lock) {
        val record = records[id]
        !closed && id !in stopIntent && record != null && record.source == source && record.kind == TransferKind.LIBBY &&
            record.libbyDownloadMethod == LibbyDownloadMethod.WEB && record.phase == JobRecord.PHASE_DOWNLOAD &&
            record.state in setOf(TransferStates.WAITING_LIBBY, TransferStates.FAILED, TransferStates.PAUSED)
    }

    /** The visible official browser has staged a one-shot, exact-job preparation. */
    fun resumePreparedLibby(id: String): Boolean {
        synchronized(lock) {
            val r = records[id] ?: return false
            if (r.kind != TransferKind.LIBBY || r.libbyDownloadMethod != LibbyDownloadMethod.WEB || r.phase != JobRecord.PHASE_DOWNLOAD ||
                r.state !in setOf(TransferStates.WAITING_LIBBY, TransferStates.PAUSED, TransferStates.FAILED)) return false
            val reference = LibbyReference.decode(r.source) ?: return false
            if (!app.mybooks.sources.libby.LibbyBrowserTransfer.hasPreparedForJob(id, reference.first, reference.second)) return false
            markQueued(r)
        }
        afterUserChange(true)
        return true
    }

    fun cancel(id: String) {
        val job: Job?
        synchronized(lock) {
            val r = records[id] ?: return
            if (r.state == TransferStates.READY || r.state == TransferStates.CANCELLED || r.phase == JobRecord.PHASE_LIBRARY) return
            stopIntent[id] = CANCEL
            if (r.kind == TransferKind.LIBBY) app.mybooks.sources.libby.LibbyBrowserTransfer.cancelJob(id)
            job = workers[id]
            job?.cancel()
        }
        scope.launch(control) {
            job?.join()
            val r = synchronized(lock) { records[id] } ?: return@launch
            if (r.state == TransferStates.READY || r.state == TransferStates.CANCELLED) return@launch
            discard(r)
            synchronized(lock) { r.state = TransferStates.CANCELLED; r.detail = null; r.error = null; r.errorCode = null; stopIntent.remove(id) }
            publish(); persistSoon(); schedule()
        }
    }

    /** Removes a finished, failed or cancelled job from the list. Failed jobs lose their partial data. */
    fun dismiss(id: String) {
        val r = synchronized(lock) { records[id]?.takeIf { it.state in TransferStates.terminal } } ?: return
        scope.launch(control) {
            if (r.state == TransferStates.FAILED) discard(r)
            synchronized(lock) { records.remove(id) }
            publish(); persistSoon()
        }
    }

    /** Starts torrent / TorBox data transfer for the chosen audio file indices (TorBox: file ids). Nothing is fetched before this. */
    fun selectFiles(id: String, indices: Set<Int>) {
        synchronized(lock) {
            val r = records[id] ?: return
            if ((r.kind != TransferKind.TORRENT && r.kind != TransferKind.TORBOX) || r.state != TransferStates.SELECTING_FILES) return
            val valid = r.files.filter { it.index in indices }
            if (valid.isEmpty()) { r.error = "Select at least one audio file."; publish(); return }
            val bytes = valid.sumOf { it.bytes }
            if (root.usableSpace < bytes + SPACE_RESERVE) {
                r.error = "Not enough free storage for the selected files; choose fewer."
                publish(); return
            }
            r.selected = valid.map { it.index }.toSet()
            r.totalBytes = bytes; r.downloadedBytes = 0
            markQueued(r)
        }
        afterUserChange(true)
    }

    /** Cache-first factory for the player: plays HLS/DASH offline packages created by this coordinator. */
    @androidx.annotation.OptIn(UnstableApi::class)
    fun playbackDataSourceFactory(): DataSource.Factory = streams.playbackDataSourceFactory()

    /** The player's only way to open `audible-encrypted:<jobId>`: the job's staging file plus its SecretStore key. */
    @androidx.annotation.OptIn(UnstableApi::class)
    fun encryptedPlaybackDataSourceFactory(): DataSource.Factory = DataSource.Factory {
        AudibleEncryptedDataSource { id -> protectedAudioOrNull?.playableSource(id, File(root, "jobs/$id")) }
    }

    /** True while an encrypted AAXC transfer or its staged ciphertext/key still exists for [id]. */
    fun hasEncryptedAudio(id: String): Boolean {
        if (!id.matches(ID_RE)) return false
        val activeJob = synchronized(lock) {
            records[id]?.let { it.kind == TransferKind.AAXC && it.state !in TransferStates.terminal } == true
        }
        if (activeJob) return true
        if (AudibleEncryptedPlayback.isRevoked(id)) return false
        val dir = File(root, "jobs/$id")
        return File(dir, "protected.aaxc").isFile || protectedAudioOrNull?.hasPending(id, dir) == true
    }

    /**
     * Cancels any in-flight AAXC transfer for [id] (preventing background conversion from completing and
     * re-attaching an M4B later) and discards its encrypted staging and secrets before returning.
     */
    suspend fun removeEncryptedAudio(id: String, notifyLibrary: Boolean = true): Boolean {
        if (!id.matches(ID_RE)) return false
        val job: Job?
        synchronized(lock) {
            val r = records[id]
            if (r != null && r.kind == TransferKind.AAXC && r.state != TransferStates.READY &&
                r.state != TransferStates.CANCELLED && r.phase != JobRecord.PHASE_LIBRARY) {
                stopIntent[id] = CANCEL
                workers[id]?.cancel()
            }
            job = workers[id]
        }
        withContext(control) {
            job?.join()
            val r = synchronized(lock) { records[id] }
            if (r != null && r.kind == TransferKind.AAXC && r.state != TransferStates.READY) {
                discard(r, notifyLibrary = notifyLibrary)
                synchronized(lock) {
                    r.state = TransferStates.CANCELLED
                    r.detail = null; r.error = null; r.errorCode = null
                    stopIntent.remove(id)
                }
                publish(); saveNow(); schedule()
            } else {
                synchronized(lock) { attached.remove(id) }
                cleanupEncryptedStaging(id, publishRevoked = true, notifyLibrary = notifyLibrary)
            }
        }
        return true
    }

    /** Remove only this download's offline stream package, while the library keeps its record. */
    suspend fun streamingPackageExists(id: String): Boolean = streams.packageExists(id)

    suspend fun removeOffline(id: String, protectedPackage: Boolean = false) {
        if (protectedPackage) {
            if (nativeOfflineRemove?.invoke(id) == true) return
            val backend = nativeAudio ?: throw TransferFailure("Protected offline audio is unavailable.")
            backend.remove(id)
        } else streams.remove(id)
    }

    /** No torrent networking should remain alive when the transfer service has become idle. */
    fun releaseIdleTorrents() {
        scope.launch(control) {
            val idle = synchronized(lock) { workers.isEmpty() && records.values.none { it.state == TransferStates.QUEUED } }
            if (idle && torrentLazy.isInitialized()) torrents.shutdown()
        }
    }

    /** Pauses everything, persists, and releases native resources. The coordinator cannot be reused. */
    fun shutdown() {
        closed = true
        unregisterPolicy?.invoke(); unregisterPolicy = null
        val running = synchronized(lock) {
            workers.keys.forEach { stopIntent[it] = PAUSE }
            workers.values.toList()
        }
        running.forEach { it.cancel() }
        scope.launch(NonCancellable) {
            running.joinAll()
            synchronized(lock) { records.values.filter { it.state == TransferStates.QUEUED }.forEach { it.state = TransferStates.PAUSED } }
            publish(); saveNow()
            if (torrentLazy.isInitialized()) runCatching { torrents.shutdown() }
            scope.coroutineContext[Job]?.cancel()
        }
    }

    // ---- hooks for TransferService ----------------------------------------------------------

    /** Android's dataSync budget ran out: pause everything (partials kept) so the service can stop. */
    fun onForegroundTimeout() = pauseAll(
        "Android limits background data transfers (a few hours per day). Downloads were paused; open the app and tap resume.",
    )

    /** The system refused to start the foreground service. */
    fun onServiceStartRefused() = pauseAll("Android did not allow a background transfer right now. Open the app and tap resume.")

    /**
     * The network policy now forbids this connection: queued network work waits and active network transfers pause with
     * partial data kept. Like every automatic pause, the user resumes explicitly. Local work (converting, saving,
     * adding to the library) continues, and a manual pause or cancel keeps priority.
     */
    private suspend fun enforceNetworkPolicy() {
        val reason = networkPolicy?.blockReason() ?: return
        val stopped = ArrayList<Pair<JobRecord, Job>>()
        synchronized(lock) {
            for (r in records.values) {
                if (r.phase != JobRecord.PHASE_DOWNLOAD) continue
                when (r.state) {
                    TransferStates.QUEUED -> { r.state = TransferStates.PAUSED; r.error = reason }
                    TransferStates.RESOLVING, TransferStates.DOWNLOADING -> {
                        val worker = workers[r.id] ?: continue
                        if (stopIntent.putIfAbsent(r.id, NETWORK) == null) { worker.cancel(); stopped += r to worker }
                    }
                }
            }
        }
        publish(); persistSoon()
        stopped.forEach { (_, worker) -> worker.join() }
        synchronized(lock) {
            for ((r, _) in stopped) {
                // A worker cancelled before its first instruction never reaches its own cancellation handler.
                if (r.state in TransferStates.active) { r.state = TransferStates.PAUSED; r.detail = null }
                if (r.state == TransferStates.PAUSED) r.error = reason
                if (stopIntent[r.id] == NETWORK) stopIntent.remove(r.id)
            }
        }
        publish(); saveNow()
    }

    private fun pauseAll(reason: String) {
        synchronized(lock) {
            for (r in records.values) {
                when {
                    r.state == TransferStates.QUEUED -> { r.state = TransferStates.PAUSED; r.error = reason }
                    r.state in TransferStates.active -> { stopIntent[r.id] = PAUSE; workers[r.id]?.cancel(); r.error = reason }
                }
            }
        }
        publish(); persistSoon()
    }

    // ---- scheduling -------------------------------------------------------------------------

    /** Selects the only audio file of a torrent / TorBox job (no choice to offer). Caller holds [lock]. */
    private fun autoSelectSingle(r: JobRecord): Boolean {
        if ((r.kind != TransferKind.TORRENT && r.kind != TransferKind.TORBOX) || r.selected != null) return false
        val only = r.files.singleOrNull() ?: return false
        if (root.usableSpace < only.bytes + SPACE_RESERVE) return false // let the user see the storage error via selectFiles
        r.selected = setOf(only.index)
        r.totalBytes = only.bytes; r.downloadedBytes = 0
        return true
    }

    private fun markQueued(r: JobRecord) {
        autoSelectSingle(r)
        r.state = if ((r.kind == TransferKind.TORRENT || r.kind == TransferKind.TORBOX) && r.files.isNotEmpty() && r.selected == null) TransferStates.SELECTING_FILES
        else if (r.kind == TransferKind.LIBBY && r.libbyDownloadMethod == LibbyDownloadMethod.WEB && r.phase == JobRecord.PHASE_DOWNLOAD &&
            LibbyReference.decode(r.source)?.let { !app.mybooks.sources.libby.LibbyBrowserTransfer.hasPreparedForJob(r.id, it.first, it.second) } != false) TransferStates.WAITING_LIBBY
        else TransferStates.QUEUED
        r.error = null; r.errorCode = null; r.detail = null
        r.remainingTime.reset(); r.estimatedRemainingSeconds = null; r.preparation = null
    }

    private fun afterUserChange(wantsService: Boolean) {
        publish(); persistSoon()
        val blocked = networkPolicy?.isBlocked() == true
        val needService = wantsService && synchronized(lock) {
            records.values.any { it.state == TransferStates.QUEUED && !(blocked && it.phase == JobRecord.PHASE_DOWNLOAD) }
        }
        if (needService) {
            try { startService() } catch (t: Throwable) {
                log("foreground service refused: ${t.javaClass.simpleName}")
                onServiceStartRefused(); return
            }
        }
        scope.launch(control) { schedule() }
    }

    private fun schedule() {
        if (closed) return
        val blockReason = networkPolicy?.blockReason()
        var held = false
        synchronized(lock) {
            for (r in records.values.sortedBy { it.createdAt }) {
                if (r.state != TransferStates.QUEUED || r.id in workers) continue
                if (blockReason != null && r.phase == JobRecord.PHASE_DOWNLOAD) {
                    r.state = TransferStates.PAUSED; r.error = blockReason; held = true
                    continue
                }
                if (workers.size >= MAX_ACTIVE) break
                if (r.kind == TransferKind.TORRENT && workers.keys.any { records[it]?.kind == TransferKind.TORRENT }) continue
                r.state = TransferStates.DOWNLOADING
                val job = scope.launch(start = CoroutineStart.LAZY) { supervise(r) }
                workers[r.id] = job
                job.invokeOnCompletion {
                    synchronized(lock) { workers.remove(r.id, job) }
                    scope.launch(control) { schedule(); releaseIdleTorrents() }
                }
                job.start()
            }
        }
        publish()
        if (held) persistSoon()
    }

    private suspend fun supervise(r: JobRecord) {
        try {
            when {
                r.phase == JobRecord.PHASE_LIBRARY -> libraryPhase(r)
                r.phase == JobRecord.PHASE_PUBLISH -> publishPhase(r)
                else -> when (r.kind) {
                    TransferKind.LIBBY -> try { runLibby(r) } catch (e: CancellationException) {
                        throw e
                    } catch (e: TransferFailure) {
                        throw e
                    } catch (failure: Exception) {
                        throw libbyDownloadTransferFailure(failure)
                    }
                    TransferKind.UPLOAD -> runUpload(r)
                    TransferKind.HTTP -> runHttp(r)
                    TransferKind.HTTP_SET -> runHttpSet(r)
                    TransferKind.AAXC -> runProtectedAudio(r)
                    TransferKind.TORRENT -> runTorrent(r)
                    TransferKind.TORBOX -> runTorBox(r)
                    TransferKind.HLS, TransferKind.DASH -> runStream(r)
                    TransferKind.OFFLINE_DRM -> runNativeOffline(r)
                    TransferKind.SOULSEEK -> runSoulseek(r)
                }
            }
        } catch (e: CancellationException) {
            synchronized(lock) {
                stopIntent.remove(r.id)
                if (r.state in TransferStates.active) r.state = TransferStates.PAUSED
                r.detail = null
            }
            publish(); saveNow()
            throw e
        } catch (e: PublishException) {
            fail(r, e.message ?: "Saving failed", needsStorage = e.needsStorageAccess)
        } catch (e: TransferFailure) {
            fail(r, e.message ?: "Download failed", errorCode = e.errorCode)
        } catch (e: Throwable) {
            log("job ${r.id} failed: ${e.javaClass.simpleName}")
            fail(r, "Unexpected error (${e.javaClass.simpleName}).")
        }
    }

    private suspend fun runUpload(r: JobRecord) {
        val runner = uploadRunner ?: throw TransferFailure("Audiobookshelf uploads are unavailable.")
        try {
            runner(r.source) { file, sent, total ->
                synchronized(lock) {
                    r.downloadedBytes = sent; r.totalBytes = total
                    r.detail = "Uploading file ${file + 1}"
                }
                publishThrottled(); persistThrottled()
            }
            synchronized(lock) { r.state = TransferStates.READY; r.detail = "Sent to Audiobookshelf" }
            publish(); saveNow()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { throw TransferFailure(failure.message ?: "Upload could not complete. Check the server.") }
    }

    private fun fail(r: JobRecord, message: String, needsStorage: Boolean = false, errorCode: TransferErrorCode? = null) {
        synchronized(lock) {
            r.state = if (needsStorage) TransferStates.NEEDS_STORAGE else TransferStates.FAILED
            r.error = message; r.errorCode = errorCode; r.detail = null
        }
        publish(); saveNow()
    }

    // ---- engines ----------------------------------------------------------------------------

    private suspend fun runProtectedAudio(r: JobRecord) {
        val decryptEngine = protectedAudioOrNull
        val legacyStarted = decryptEngine != null && decryptEngine.hasPending(r.id, jobDir(r.id))
        val choice = app.mybooks.sources.audible.AudibleAudioChoice.parse(r.source)
        val native = if (legacyStarted || (decryptEngine != null && choice?.enhanced == false)) null else nativeAudio?.tryDownload(r.id, r.source, r.title,
            onStatus = { state, detail -> setState(r, state, detail) },
            onProgress = { done, total -> progress(r, done, total) })
        if (native != null) {
            currentCoroutineContext().ensureActive()
            synchronized(lock) {
                r.published = listOf(native)
                r.phase = JobRecord.PHASE_LIBRARY
                r.fraction = 1f
            }
            saveNow()
            libraryPhase(r)
            return
        }
        if (decryptEngine == null) throw TransferFailure("Protected offline audio is unavailable for this book or device.")
        if (choice?.enhanced == true) throw TransferFailure("Protected HQ audio is unavailable for this book or device. Choose Download M4B instead.")
        val staged = decryptEngine.download(r.id, choice?.recordingLocator ?: r.source, r.title, jobDir(r.id),
            onStatus = { state, detail -> setState(r, state, detail) },
            onProgress = { done, total -> progress(r, done, total) },
            onPreparation = { update ->
                val changed = synchronized(lock) {
                    val changed = r.preparation?.step != update.step
                    if (changed) r.remainingTime.reset()
                    r.preparation = update
                    r.detail = update.step.label
                    r.estimatedRemainingSeconds = r.remainingTime.update(update.processedMs, update.durationMs)
                    changed
                }
                if (changed) publish() else publishThrottled()
            },
            onPlayableReady = { audio -> attachPlayable(r, audio) })
        synchronized(lock) { r.staged = listOf(staged); r.phase = JobRecord.PHASE_PUBLISH }
        saveNow()
        publishPhase(r)
    }

    /**
     * The finished encrypted file plays at once: the library takes it as a temporary track before conversion starts.
     * Once per process run; the library treats a repeated hand-off as a no-op, so a later attach failure never
     * blocks the conversion that publishes the real file.
     */
    private suspend fun attachPlayable(r: JobRecord, audio: DownloadedAudio) {
        currentCoroutineContext().ensureActive()
        if (!synchronized(lock) { attached.add(r.id) }) return
        try { onComplete(r.toJob(), listOf(audio)) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { log("job ${r.id} playable attach failed: ${e.javaClass.simpleName}") }
    }

    private suspend fun runLibby(r: JobRecord) {
        val client = libbyFactory?.invoke() ?: throw TransferFailure("Libby downloads are unavailable.")
        val reference = LibbyReference.decode(r.source) ?: throw TransferFailure("Invalid Libby loan reference.")
        setState(r, TransferStates.RESOLVING, "Refreshing the Libby loan")
        val loans = try { client.loans() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { throw app.mybooks.sources.libby.LibbyDownloadFailure("refreshing the loan", failure) }
        val loan = loans.firstOrNull { it.cardId == reference.first && it.id == reference.second }
            ?: throw TransferFailure("This loan is no longer available. Renew it in Libby, then resume.")
        setState(r, TransferStates.DOWNLOADING)
        val dir = jobDir(r.id)
        // A restarted attempt resolves a fresh playlist and starts a clean private part set.
        // Never mix parts from a previous fulfillment with a renewed loan.
        val partsDir = File(dir, "libby-parts")
        deleteTree(partsDir)
        val local = if (r.libbyDownloadMethod == LibbyDownloadMethod.WEB) app.mybooks.sources.libby.LibbyBrowserTransfer.consumeVerifiedParts(loan, r.id) else null
        val onProgress: (Int) -> Unit = { percent ->
            synchronized(lock) {
                if (r.totalBytes <= 0L) {
                    r.fraction = percent.coerceIn(0, 100) / 100f
                    r.downloadedBytes = 0L; r.totalBytes = 0L
                }
            }
            publishThrottled()
        }
        val onTransferProgress: (Long, Long, String?) -> Unit = { done, total, detail ->
            if (total > 0L) {
                synchronized(lock) { r.fraction = (done.toDouble() / total).toFloat().coerceIn(0f, 1f) }
                progress(r, done, total, detail)
            } else {
                synchronized(lock) { if (detail != null) r.detail = detail }
                publishThrottled()
            }
        }
        try {
        val audio = if (local != null) client.acceptVerifiedBrowserParts(local, onProgress)
            else if (r.libbyDownloadMethod == LibbyDownloadMethod.WEB) client.downloadPrepared(loan, r.id, partsDir, onProgress, onTransferProgress, requireBrowser = true)
            else client.downloadNative(loan, partsDir, onProgress, onTransferProgress)
        setState(r, TransferStates.PROCESSING, "Preparing library tracks")
        val staged = if (r.libbySingleM4b) {
            val output = File(dir, "libby.m4b")
            LibbyAudioConverter().convert(audio.parts, audio.chapters, loan.title, loan.author, output) { update ->
                val changed = synchronized(lock) {
                    val changed = r.preparation?.step != update.step
                    if (changed) r.remainingTime.reset()
                    r.preparation = update
                    r.detail = update.step.label
                    r.estimatedRemainingSeconds = r.remainingTime.update(update.processedMs, update.durationMs)
                    changed
                }
                if (changed) publish() else publishThrottled()
            }
            listOf(StagedFile(output.name, FileNames.sanitize(loan.title) + ".m4b", "audio/mp4", output.length()))
        } else LibbyMultipart.stage(audio, dir) { file -> LibbyAudioConverter().partDurationMs(file) }
        currentCoroutineContext().ensureActive()
        synchronized(lock) {
            r.staged = staged
            r.downloadedBytes = staged.sumOf { it.bytes }; r.totalBytes = r.downloadedBytes
            r.phase = JobRecord.PHASE_PUBLISH
        }
        saveNow()
        publishPhase(r)
        } finally { local?.let(app.mybooks.sources.libby.LibbyBrowserTransfer::releaseVerifiedParts) }
    }

    private suspend fun runHttp(r: JobRecord) {
        val dir = jobDir(r.id)
        val part = File(dir, "data.part")
        setState(r, TransferStates.DOWNLOADING)
        val res = http.download(
            r.source, part, r.title,
            onProgress = { d, t -> progress(r, d, t) },
            onRetry = { msg -> synchronized(lock) { r.detail = msg }; publish() },
        )
        setState(r, TransferStates.PROCESSING)
        val final = File(dir, "data.audio")
        Files.move(part.toPath(), final.toPath(), StandardCopyOption.REPLACE_EXISTING)
        File(part.path + ".meta").delete()
        synchronized(lock) {
            r.staged = listOf(StagedFile("data.audio", res.name, res.mimeType, res.bytes))
            r.downloadedBytes = res.bytes; r.totalBytes = res.bytes
            r.phase = JobRecord.PHASE_PUBLISH
        }
        saveNow()
        publishPhase(r)
    }

    /**
     * Multi-file HTTPS set. The job only holds an opaque `sourceId:bookId`; the (possibly signed) file URLs are
     * resolved again on every run, kept in memory, and never persisted or logged.
     */
    private suspend fun runHttpSet(r: JobRecord) {
        val resolver = httpFilesResolver ?: throw TransferFailure("This source's downloads are not available.")
        val dir = jobDir(r.id)
        setState(r, TransferStates.RESOLVING, "Asking the source for the file list")
        val inputs = try {
            resolver(r.source)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("job ${r.id} source resolve failed: ${e.javaClass.simpleName}")
            throw TransferFailure("The source could not list the audio files. Check the connection and tap resume.", retryable = true)
        }
        synchronized(lock) {
            r.files = inputs.mapIndexed { index, file -> TorrentFileChoice(index, file.name.ifBlank { "Audio file ${index + 1}" }, file.expectedBytes ?: 0) }
            r.selected = r.files.map { it.index }.toSet()
        }
        setState(r, TransferStates.DOWNLOADING)
        val staged = httpSetFactory().download(
            inputs, dir,
            onStatus = { d -> synchronized(lock) { r.detail = d }; publishThrottled() },
            onProgress = { done, total -> progress(r, done, total) },
        )
        setState(r, TransferStates.PROCESSING)
        synchronized(lock) {
            r.staged = staged
            r.downloadedBytes = staged.sumOf { it.bytes }; r.totalBytes = r.downloadedBytes
            r.phase = JobRecord.PHASE_PUBLISH
        }
        saveNow()
        publishPhase(r)
    }

    private suspend fun runTorrent(r: JobRecord) {
        val dir = jobDir(r.id)
        val engine = torrents
        val infoFile = File(dir, "meta.torrent")
        var bytes = infoFile.takeIf { it.isFile }?.readBytes()
        if (bytes == null) {
            setState(r, TransferStates.RESOLVING, "Fetching torrent metadata (up to ${METADATA_TIMEOUT_S}s)")
            bytes = engine.fetchMetadata(r.source, METADATA_TIMEOUT_S, File(dir, "fetch"))
                ?: throw TransferFailure(
                    "No torrent metadata arrived within ${METADATA_TIMEOUT_S} seconds. The magnet may have no reachable " +
                        "peers, or this network may block DHT and trackers. Tap resume to try again.",
                )
            TorrentEngine.writeAtomically(infoFile, bytes)
        }
        if (r.files.isEmpty()) {
            val meta = try { engine.parse(bytes) } catch (e: Exception) {
                infoFile.delete()
                throw TransferFailure("The torrent metadata was invalid.", cause = e)
            }
            val audio = meta.files.filter { FileNames.isAudioName(it.path) }
                .map { TorrentFileChoice(it.index, it.path.take(250), it.bytes) }
            if (audio.isEmpty()) throw TransferFailure("This torrent contains no audio files. Non-audio files are never downloaded.")
            synchronized(lock) { r.files = audio.sortedWith(choicePathOrder) }
        }
        val selected = synchronized(lock) { autoSelectSingle(r); r.selected }
        if (selected == null) {
            // Rest here: no payload is requested until the UI calls selectFiles().
            setState(r, TransferStates.SELECTING_FILES, "Choose which audio files to download")
            saveNow()
            return
        }
        setState(r, TransferStates.DOWNLOADING)
        val saveDir = File(dir, "data")
        engine.download(bytes, saveDir, File(dir, "resume.fastresume"), selected) { done, total, detail ->
            progress(r, done, total, detail)
        }
        setState(r, TransferStates.PROCESSING)
        val meta = engine.parse(bytes)
        val base = saveDir.canonicalFile
        val entries = selected.map { i ->
            meta.files.firstOrNull { it.index == i } ?: throw TransferFailure("A selected file is missing from the torrent.")
        }.sortedWith(Comparator<TorrentEngine.Entry> { a, b -> naturalOrder.compare(sourcePathOrder(a.path), sourcePathOrder(b.path)) }.thenBy { it.index })
        val staged = entries.map { entry ->
            val f = File(saveDir, entry.path).canonicalFile
            if (!f.path.startsWith(base.path + File.separator) || !f.isFile || f.length() != entry.bytes) {
                throw TransferFailure("A downloaded torrent file is missing or has an unexpected size.")
            }
            torrentStagedFile("data/" + base.toPath().relativize(f.toPath()).toString(), entry.path, f, entry.bytes)
        }
        synchronized(lock) { r.staged = staged; r.phase = JobRecord.PHASE_PUBLISH }
        saveNow()
        publishPhase(r)
    }

    /** Cloud route: TorBox fetches the torrent, we download only the chosen audio files over HTTPS. */
    private suspend fun runTorBox(r: JobRecord) {
        val dir = jobDir(r.id)
        val engine = torBox
        if (r.files.isEmpty()) {
            setState(r, TransferStates.RESOLVING, "Asking TorBox for the file list")
            val audio = engine.resolve(r.source, dir) { d -> synchronized(lock) { r.detail = d }; publish() }
                .filter { FileNames.isAudioName(it.name) }
            if (audio.isEmpty()) throw TransferFailure("This torrent contains no audio files. Non-audio files are never downloaded.")
            synchronized(lock) { r.files = audio.sortedWith(choicePathOrder) }
        }
        val selected = synchronized(lock) { autoSelectSingle(r); r.selected }
        if (selected == null) {
            setState(r, TransferStates.SELECTING_FILES, "Choose which audio files to download")
            saveNow()
            return
        }
        setState(r, TransferStates.DOWNLOADING, "Preparing in TorBox")
        val files = synchronized(lock) { r.files }
        val staged = engine.download(
            r.source, dir, files, selected,
            onStatus = { d -> synchronized(lock) { r.detail = d }; publishThrottled() },
            onProgress = { done, total -> progress(r, done, total) },
        )
        setState(r, TransferStates.PROCESSING)
        synchronized(lock) { r.staged = staged; r.phase = JobRecord.PHASE_PUBLISH }
        saveNow()
        publishPhase(r)
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private suspend fun runStream(r: JobRecord) {
        val engine = streams
        setState(r, TransferStates.DOWNLOADING, "Preparing stream")
        var complete = false
        try {
            engine.start(r.id, r.source, r.kind)
            while (!complete) {
                currentCoroutineContext().ensureActive()
                val s = engine.snapshot(r.id)
                if (s != null) {
                    when (s.state) {
                        androidx.media3.exoplayer.offline.Download.STATE_COMPLETED -> complete = true
                        androidx.media3.exoplayer.offline.Download.STATE_FAILED -> throw TransferFailure(
                            "The stream download failed. The link may have expired or the connection was lost.",
                        )
                        else -> synchronized(lock) {
                            r.downloadedBytes = s.bytes
                            r.totalBytes = s.totalBytes
                            r.fraction = if (s.percent >= 0f) s.percent / 100f else r.fraction
                            r.detail = if (s.state == androidx.media3.exoplayer.offline.Download.STATE_QUEUED) {
                                "Waiting for network"
                            } else null
                        }
                    }
                }
                publishThrottled(); persistThrottled()
                if (!complete) delay(1000)
            }
        } finally {
            if (!complete) withContext(NonCancellable) { runCatching { engine.pause(r.id) } }
        }
        val mime = if (r.kind == TransferKind.HLS) MimeTypes.APPLICATION_M3U8 else MimeTypes.APPLICATION_MPD
        synchronized(lock) {
            r.fraction = 1f
            r.published = listOf(DownloadedAudio(r.source, "${r.title} (offline package)", mime, offlinePackage = true))
            r.phase = JobRecord.PHASE_LIBRARY
        }
        saveNow()
        libraryPhase(r)
    }

    private suspend fun runNativeOffline(r: JobRecord) {
        val download = nativeOfflineDownload ?: throw TransferFailure("Offline DRM downloads are unavailable.")
        setState(r, TransferStates.DOWNLOADING)
        val asset = download(
            r.id,
            r.source,
            r.title,
            { state, detail -> setState(r, state, detail) },
            { done, total -> progress(r, done, total) },
        )
        currentCoroutineContext().ensureActive()
        synchronized(lock) {
            r.published = listOf(asset)
            r.phase = JobRecord.PHASE_LIBRARY
            r.fraction = 1f
            r.downloadedBytes = asset.sizeBytes
            r.totalBytes = asset.sizeBytes
        }
        saveNow()
        libraryPhase(r)
    }

    private suspend fun runSoulseek(r: JobRecord) {
        val offerId = r.source.substringAfter("soulseek:")
        val dir = jobDir(r.id)
        setState(r, TransferStates.DOWNLOADING, "Connecting to Soulseek")
        val results = try {
            soulseek.downloadOffer(
                offerId = offerId,
                stagingDir = dir,
                onStatus = { state, detail -> setState(r, state, detail) },
                onProgress = { done, total -> progress(r, done, total) },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: TransferFailure) {
            throw failure
        } catch (e: app.mybooks.sources.soulseek.SoulseekAuthException) {
            throw TransferFailure(e.message ?: "Soulseek sign-in failed.", cause = e)
        } catch (e: app.mybooks.sources.soulseek.SoulseekTransferDeniedException) {
            throw TransferFailure(e.message ?: "Peer denied file transfer.", cause = e)
        } catch (e: app.mybooks.sources.soulseek.SoulseekException) {
            throw TransferFailure(e.message ?: "Soulseek download failed.", cause = e)
        }
        if (results.isEmpty()) {
            throw TransferFailure("No Soulseek audio files were downloaded.")
        }
        setState(r, TransferStates.PROCESSING, "Checking audio files")
        val base = dir.canonicalFile
        val staged = results.map { item ->
            val file = File(dir, item.relativePath).canonicalFile
            if (!file.path.startsWith(base.path + File.separator) || !file.isFile) {
                throw TransferFailure("A downloaded Soulseek file is missing from staging.")
            }
            val actualBytes = file.length()
            if (actualBytes <= 0L) {
                throw TransferFailure("A downloaded Soulseek file was empty.")
            }
            soulseekStagedFile(item.relativePath, item.displayName, file, actualBytes)
        }
        val totalBytes = staged.sumOf { it.bytes }
        synchronized(lock) {
            r.staged = staged
            r.downloadedBytes = totalBytes
            r.totalBytes = totalBytes
            r.phase = JobRecord.PHASE_PUBLISH
        }
        saveNow()
        publishPhase(r)
    }

    // ---- publish + library ------------------------------------------------------------------

    private suspend fun publishPhase(r: JobRecord) {
        var dest = synchronized(lock) { r.destUri }
        if (dest == null || publisher.checkWritable(dest) != null) dest = destination()
        if (dest == null) {
            throw PublishException("Choose an audiobook folder to finish saving this download.", needsStorageAccess = true)
        }
        publisher.checkWritable(dest)?.let { throw PublishException(it, needsStorageAccess = true) }
        synchronized(lock) { r.destUri = dest }
        val dir = jobDir(r.id)
        val base = dir.canonicalFile
        val job = currentCoroutineContext().job
        synchronized(lock) { r.pendingDoc?.also { r.pendingDoc = null } }?.let { publisher.deleteCreated(it) }
        synchronized(lock) { r.savingCalibrationEligible = r.published.isEmpty() }
        setState(r, TransferStates.PUBLISHING)
        val staged = synchronized(lock) {
            r.savingTotalBytes = r.staged.sumOf { it.bytes }
            r.savingBytes = r.staged.take(r.published.size).sumOf { it.bytes }
            r.staged
        }
        for ((i, sf) in staged.withIndex()) {
            if (i < synchronized(lock) { r.published.size }) continue
            val src = File(dir, sf.path).canonicalFile
            if (!src.path.startsWith(base.path + File.separator) || !src.isFile || src.length() != sf.bytes) {
                synchronized(lock) { r.phase = JobRecord.PHASE_DOWNLOAD; r.staged = emptyList(); r.published = emptyList() }
                throw TransferFailure("A downloaded file went missing before it could be saved. Tap resume to download again.")
            }
            synchronized(lock) { r.detail = "Saving file ${i + 1} of ${staged.size}" }
            publish()
            val audio = publisher.publish(
                dest, r.bookDir, src, sf.name, sf.mime,
                onCreated = { uri -> synchronized(lock) { r.pendingDoc = uri }; saveNow() },
                onProgress = { copied ->
                    synchronized(lock) {
                        r.savingBytes = staged.take(i).sumOf { it.bytes } + copied
                        r.estimatedRemainingSeconds = r.remainingTime.update(r.savingBytes, r.savingTotalBytes)
                    }
                    publishThrottled()
                },
                checkActive = { job.ensureActive() },
            )
            synchronized(lock) { r.published = r.published + audio.copy(durationMs = sf.durationMs, sizeBytes = sf.bytes, chapters = sf.chapters); r.pendingDoc = null }
            saveNow()
            src.delete()
        }
        if (synchronized(lock) { r.published.isEmpty() }) throw TransferFailure("Nothing was downloaded.")
        synchronized(lock) { r.phase = JobRecord.PHASE_LIBRARY }
        saveNow()
        libraryPhase(r)
    }

    private suspend fun libraryPhase(r: JobRecord) {
        setState(r, TransferStates.PUBLISHING, "Adding to library")
        val assets = synchronized(lock) { r.published }
        try {
            onComplete(r.toJob(), assets)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("onComplete failed: ${e.javaClass.simpleName}")
            throw TransferFailure("The files were saved but could not be added to the library. Tap resume to retry.", cause = e)
        }
        if (r.kind == TransferKind.AAXC) {
            // The library row points at the converted file now and onComplete has awaited the player swap.
            // Block any new opens, wait (bounded) for the old encrypted reader to close, then remove key before staging.
            synchronized(lock) { attached.remove(r.id) }
            cleanupEncryptedStaging(r.id, publishRevoked = false, notifyLibrary = false)
        }
        if (r.kind == TransferKind.TORRENT || r.kind == TransferKind.TORBOX || r.kind == TransferKind.HTTP || r.kind == TransferKind.HTTP_SET || r.kind == TransferKind.LIBBY || r.kind == TransferKind.SOULSEEK) deleteTree(jobDir(r.id))
        synchronized(lock) {
            if (r.kind == TransferKind.AAXC && r.measuredPipelineStep == 4 && r.savingCalibrationEligible) {
                pipelineTiming.record(4, r.totalBytes, monotonicMs() - r.pipelineStepStartedMs)
                r.measuredPipelineStep = 0
            }
            r.state = TransferStates.READY; r.detail = null; r.error = null; r.errorCode = null
            r.downloadedBytes = r.totalBytes.coerceAtLeast(r.downloadedBytes)
        }
        if (r.kind == TransferKind.AAXC) pipelineTiming.save()
        publish(); saveNow()
    }

    /** Removes everything this job created: staging, stream cache entries and published documents. */
    private suspend fun discard(r: JobRecord, notifyLibrary: Boolean = true) {
        val (docs, pending) = synchronized(lock) { r.published.filter { !it.offlinePackage }.map { it.uri } to r.pendingDoc }
        docs.forEach { publisher.deleteCreated(it) }
        pending?.let { publisher.deleteCreated(it) }
        if (r.kind == TransferKind.AAXC) {
            synchronized(lock) { attached.remove(r.id) }
            nativeAudio?.remove(r.id)
            cleanupEncryptedStaging(r.id, publishRevoked = true, notifyLibrary = notifyLibrary)
        } else {
            deleteTree(jobDir(r.id))
        }
        if (r.kind == TransferKind.HLS || r.kind == TransferKind.DASH) {
            withTimeoutOrNull(5_000) { runCatching { streams.remove(r.id) } }
        }
        if (r.kind == TransferKind.OFFLINE_DRM) {
            withTimeoutOrNull(10_000) { runCatching { nativeOfflineRemove?.invoke(r.id) } }
        }
        synchronized(lock) { r.published = emptyList(); r.pendingDoc = null; r.staged = emptyList() }
    }

    /**
     * Revokes in-place encrypted playback for [id], awaits open readers up to a bounded timeout, and deletes the
     * SecretStore key BEFORE deleting staging files (deferring both to the reader's close callback if still open).
     */
    private suspend fun cleanupEncryptedStaging(id: String, publishRevoked: Boolean, notifyLibrary: Boolean) {
        AudibleEncryptedPlayback.revoke(id)
        if (publishRevoked) {
            AudibleEncryptedPlayback.publishAndAwait(AudibleEncryptedPlayback.Event.Revoked(id, clearLibraryTracks = notifyLibrary))
        }
        val closed = AudibleEncryptedPlayback.awaitReadersClosed(id)
        val dir = File(root, "jobs/$id")
        val cleanedNow = AudibleEncryptedPlayback.runWhenReadersClosed(id) {
            protectedAudioOrNull?.forget(id)
            deleteTree(dir)
        }
        if (!closed && !cleanedNow) {
            log("job $id encrypted reader still open after timeout; deferring staging cleanup")
        }
    }

    // ---- state helpers ----------------------------------------------------------------------

    private fun setState(r: JobRecord, state: String, detail: String? = null) {
        synchronized(lock) {
            if (r.state != state) {
                r.remainingTime.reset(); r.estimatedRemainingSeconds = null; r.preparation = null
            }
            r.state = state; r.detail = detail; r.error = null; r.errorCode = null
        }
        publish(); persistSoon()
    }

    private fun progress(r: JobRecord, done: Long, total: Long, detail: String? = null) {
        synchronized(lock) {
            r.downloadedBytes = done
            r.totalBytes = total
            r.estimatedRemainingSeconds = r.remainingTime.update(done, total)
            if (detail != null) r.detail = detail
        }
        publishThrottled(); persistThrottled()
    }

    private fun monotonicMs() = System.nanoTime() / 1_000_000

    // Called under the coordinator lock. Record only completed phases, never paused work.
    private fun updatePipelineTiming(r: JobRecord) {
        if (r.kind != TransferKind.AAXC) return
        val now = monotonicMs()
        val step = r.toJob().pipelineStep() ?: return
        if (r.state !in TransferStates.active) {
            r.measuredPipelineStep = 0
            r.savingCalibrationEligible = false
            r.estimatedTotalRemainingSeconds = null
            return
        }
        if (step != r.measuredPipelineStep) {
            if (step == r.measuredPipelineStep + 1 && r.measuredPipelineStep in 2..3) {
                pipelineTiming.record(r.measuredPipelineStep, r.totalBytes, now - r.pipelineStepStartedMs)
            }
            r.measuredPipelineStep = step
            r.pipelineStepStartedMs = now
        }
        r.estimatedTotalRemainingSeconds = pipelineTiming.remaining(step, r.totalBytes,
            r.estimatedRemainingSeconds, now - r.pipelineStepStartedMs)
    }

    private fun publish() {
        lastPublish = System.nanoTime()
        synchronized(lock) {
            _jobs.value = records.values.sortedByDescending { it.createdAt }.map { updatePipelineTiming(it); it.toJob() }
            _activeCount.value = _jobs.value.count { it.state !in TransferStates.terminal }
        }
    }

    private fun publishThrottled() { if (System.nanoTime() - lastPublish > 400_000_000L) publish() }

    private fun persistThrottled() { if (System.nanoTime() - lastPersist > 5_000_000_000L) persistSoon() }

    private fun persistSoon() {
        if (saveQueued.compareAndSet(false, true)) scope.launch(control) { saveQueued.set(false); saveNow() }
    }

    private fun saveNow() {
        lastPersist = System.nanoTime()
        try {
            synchronized(lock) {
                val ready = records.values.filter { it.state == TransferStates.READY }.sortedBy { it.createdAt }
                ready.dropLast(MAX_KEPT_READY).forEach { records.remove(it.id) }
                store.save(records.values.filter { it.state != TransferStates.CANCELLED })
            }
        } catch (e: IOException) {
            log("could not persist jobs: ${e.javaClass.simpleName}")
        }
    }

    /** Never include URLs or exception messages here: they can carry tokens. */
    private fun log(msg: String) {
        try { Log.w(TAG, msg) } catch (_: Throwable) { }
    }

    private fun jobDir(id: String): File {
        require(id.matches(ID_RE)) { "bad job id" }
        return File(root, "jobs/$id").also { it.mkdirs() }
    }

    private fun pruneOrphanDirs() {
        val keep = synchronized(lock) { records.keys.toSet() }
        File(root, "jobs").listFiles()?.filter { it.isDirectory && it.name.matches(ID_RE) && it.name !in keep }
            ?.forEach { deleteTree(it) }
    }

    /** Deletes [dir] if (and only if) it is inside this coordinator's private staging area. Never follows symlinks. */
    private fun deleteTree(dir: File) {
        val jobs = File(root, "jobs").canonicalFile
        val target = runCatching { dir.canonicalFile }.getOrNull() ?: return
        if (!target.path.startsWith(jobs.path + File.separator) || !dir.exists()) return
        try {
            Files.walkFileTree(dir.toPath(), object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.deleteIfExists(file); return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(d: Path, exc: IOException?): FileVisitResult {
                    Files.deleteIfExists(d); return FileVisitResult.CONTINUE
                }
            })
        } catch (_: IOException) {
        }
    }

    companion object {
        private const val TAG = "Transfers"
        private const val PAUSE = "pause"
        private const val CANCEL = "cancel"
        private const val NETWORK = "network"
        private const val MAX_ACTIVE = 3
        private const val MAX_KEPT_READY = 20
        private const val METADATA_TIMEOUT_S = 90
        private const val SPACE_RESERVE = 128L * 1024 * 1024
        private val ID_RE = Regex("^[0-9a-f-]{36}$")
        private val RESUMABLE = setOf(TransferStates.PAUSED, TransferStates.FAILED, TransferStates.NEEDS_STORAGE)
    }
}

/**
 * Torrent payloads are untrusted: only files whose bytes sniff as audio are published, and the sniffed type
 * (not the extension) is recorded. The selection only offers audio-named files, so a failed sniff means a mislabelled file.
 */
internal fun torrentStagedFile(relPath: String, torrentPath: String, file: File, bytes: Long): StagedFile {
    val sniffed = FileNames.sniff(file) ?: throw TransferFailure("A downloaded torrent file is not a recognised audio file.")
    var name = FileNames.sanitize(torrentPath.substringAfterLast('/'))
    val ext = FileNames.extension(name)
    name = when {
        ext !in FileNames.audioExtensions -> "${name.trimEnd('.')}.${sniffed.extension}"
        FileNames.mimeForExtension(ext) != sniffed.mimeType -> "${name.substringBeforeLast('.')}.${sniffed.extension}"
        else -> name
    }
    return StagedFile(relPath, name, sniffed.mimeType, bytes)
}

/** Untrusted peer-to-peer payloads must sniff as recognised audio before being published. */
internal fun soulseekStagedFile(relPath: String, displayName: String, file: File, bytes: Long): StagedFile {
    val sniffed = FileNames.sniff(file) ?: throw TransferFailure("A downloaded Soulseek file is not a recognised audio file.")
    var name = FileNames.sanitize(displayName.substringAfterLast('/').substringAfterLast('\\'))
    val ext = FileNames.extension(name)
    name = when {
        ext !in FileNames.audioExtensions -> "${name.trimEnd('.')}.${sniffed.extension}"
        FileNames.mimeForExtension(ext) != sniffed.mimeType -> "${name.substringBeforeLast('.')}.${sniffed.extension}"
        else -> name
    }
    return StagedFile(relPath, name, sniffed.mimeType, bytes)
}
