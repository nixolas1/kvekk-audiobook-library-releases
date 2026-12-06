package app.mybooks.sources.hoopla

import android.content.Context
import android.media.MediaDrm
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.dash.offline.DashDownloader
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionEventListener
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallback
import androidx.media3.exoplayer.drm.OfflineLicenseHelper
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import app.mybooks.downloads.DownloadedAudio
import app.mybooks.downloads.TransferFailure
import app.mybooks.downloads.TransferStates
import app.mybooks.playback.AudioChapter
import app.mybooks.sources.SourceException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Abstraction over Media3 `DownloadHelper`, `OfflineLicenseHelper`, `DashDownloader`, and `SimpleCache`
 * so the offline state machine, journal, and expiration checks are unit-testable on the JVM.
 */
internal interface HooplaOfflineDrmBackend {
    data class PreparedManifest(
        val downloadRequest: Any,
        val hasAudioDrm: Boolean,
        val drmFormat: Any? = null,
        val durationMs: Long = 0L,
    )

    suspend fun prepareDashManifest(manifestUrl: String, titleId: String): PreparedManifest
    suspend fun acquireOfflineLicense(prepared: PreparedManifest, grant: HooplaPlaybackGrant): ByteArray
    suspend fun licenseDurationsRemainingSec(keySetId: ByteArray): Pair<Long, Long>
    suspend fun releaseOfflineLicense(keySetId: ByteArray)
    suspend fun downloadSegments(prepared: PreparedManifest, onProgress: (Long, Long) -> Unit): Long
    suspend fun removeSegments(titleId: String, manifestUrl: String)
    fun wrapPlaybackDataSourceFactory(upstream: DataSource.Factory): DataSource.Factory
}

@OptIn(UnstableApi::class)
internal class AndroidHooplaOfflineDrmBackend(
    context: Context,
    private val cacheDir: File,
    private val drmHttpClient: OkHttpClient = HooplaPlayback.defaultDrmOkHttpClient(),
    private val licenseUrl: HttpUrl = HooplaPlayback.DEFAULT_LICENSE_URL,
    private val allowCustomLicenseUrlForTests: Boolean = false,
) : HooplaOfflineDrmBackend {
    private val appContext = context.applicationContext
    private val cache: SimpleCache by lazy { sharedCache(appContext, cacheDir) }

    private val httpUpstream: DefaultHttpDataSource.Factory by lazy {
        DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(20_000)
            .setReadTimeoutMs(30_000)
            .setAllowCrossProtocolRedirects(false)
    }

    private val writableCacheFactory: CacheDataSource.Factory by lazy {
        CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(httpUpstream)
    }

    private val cacheOnlyRemovalFactory: CacheDataSource.Factory by lazy {
        val noNetworkUpstream = DataSource.Factory {
            object : DataSource {
                override fun addTransferListener(transferListener: TransferListener) = Unit
                override fun open(dataSpec: DataSpec): Long = throw IOException("Cache-only removal")
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = -1
                override fun getUri(): Uri? = null
                override fun close() = Unit
            }
        }
        CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(noNetworkUpstream)
            .setCacheWriteDataSinkFactory(null)
    }

    @Suppress("DEPRECATION")
    override suspend fun prepareDashManifest(
        manifestUrl: String,
        titleId: String,
    ): HooplaOfflineDrmBackend.PreparedManifest = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { cont ->
            val item = MediaItem.Builder()
                .setUri(Uri.parse(manifestUrl))
                .setMimeType(MimeTypes.APPLICATION_MPD)
                .build()
            val params = DownloadHelper.getDefaultTrackSelectorParameters(appContext).buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
            val helper = DownloadHelper.forMediaItem(item, params, DefaultRenderersFactory(appContext), httpUpstream)
            cont.invokeOnCancellation { helper.release() }
            helper.prepare(object : DownloadHelper.Callback {
                override fun onPrepared(helper: DownloadHelper, tracksInfoAvailable: Boolean) {
                    try {
                        val dashManifest = helper.manifest as? DashManifest
                        if (dashManifest?.dynamic == true) {
                            helper.release()
                            cont.resumeWithException(TransferFailure("Live streams cannot be downloaded for offline listening."))
                            return
                        }
                        var audioFormat: Format? = null
                        var drmAudioFormat: Format? = null
                        for (period in 0 until helper.periodCount) {
                            val groups = helper.getTracks(period).groups
                            for (group in groups) {
                                if (group.type != C.TRACK_TYPE_AUDIO) continue
                                for (i in 0 until group.length) {
                                    val fmt = group.getTrackFormat(i)
                                    if (audioFormat == null) audioFormat = fmt
                                    if (drmAudioFormat == null && fmt.drmInitData != null) drmAudioFormat = fmt
                                }
                            }
                        }
                        if (audioFormat == null) {
                            helper.release()
                            cont.resumeWithException(TransferFailure("This Hoopla stream has no playable audio track."))
                            return
                        }
                        val chosenFormat = drmAudioFormat ?: audioFormat
                        val durationMs = dashManifest?.durationMs?.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
                        val request = helper.getDownloadRequest(titleId, null)
                        helper.release()
                        cont.resume(
                            HooplaOfflineDrmBackend.PreparedManifest(
                                downloadRequest = request,
                                hasAudioDrm = chosenFormat.drmInitData != null,
                                drmFormat = chosenFormat,
                                durationMs = durationMs,
                            ),
                        )
                    } catch (error: Exception) {
                        helper.release()
                        cont.resumeWithException(TransferFailure("This Hoopla stream could not be prepared.", cause = error))
                    }
                }

                override fun onPrepareError(helper: DownloadHelper, e: IOException) {
                    helper.release()
                    cont.resumeWithException(
                        TransferFailure("Could not open Hoopla audio stream. Check your connection.", retryable = true, cause = e),
                    )
                }
            })
        }
    }

    override suspend fun acquireOfflineLicense(
        prepared: HooplaOfflineDrmBackend.PreparedManifest,
        grant: HooplaPlaybackGrant,
    ): ByteArray = withContext(Dispatchers.IO) {
        if (!MediaDrm.isCryptoSchemeSupported(C.WIDEVINE_UUID)) {
            throw TransferFailure("Widevine DRM is unavailable on this device. You can still stream Hoopla online or use the Hoopla app.")
        }
        val format = prepared.drmFormat as? Format
            ?: throw TransferFailure("Hoopla stream did not provide DRM format metadata.")
        val callback = HooplaWidevineDrmCallback(
            grant = grant,
            client = drmHttpClient,
            licenseUrl = licenseUrl,
            allowCustomUrlsForTests = allowCustomLicenseUrlForTests,
        )
        val manager = DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
            .build(callback)
        val helper = OfflineLicenseHelper(manager, DrmSessionEventListener.EventDispatcher())
        try {
            val keySetId = helper.downloadLicense(format)
            if (keySetId.isEmpty()) {
                throw TransferFailure("Hoopla did not return an offline license for this title.")
            }
            keySetId
        } catch (error: CancellationException) {
            throw error
        } catch (error: TransferFailure) {
            throw error
        } catch (error: Exception) {
            throw TransferFailure(
                "Hoopla did not grant an offline license for this title on this device. You can still stream it while online or download it in the Hoopla app.",
                cause = error,
            )
        } finally {
            runCatching { helper.release() }
        }
    }

    override suspend fun licenseDurationsRemainingSec(keySetId: ByteArray): Pair<Long, Long> = withContext(Dispatchers.IO) {
        if (!MediaDrm.isCryptoSchemeSupported(C.WIDEVINE_UUID)) return@withContext -1L to -1L
        val noNetworkCallback = object : MediaDrmCallback {
            override fun executeProvisionRequest(uuid: UUID, request: ExoMediaDrm.ProvisionRequest): ByteArray =
                throw IOException("Offline license check cannot use network.")

            override fun executeKeyRequest(uuid: UUID, request: ExoMediaDrm.KeyRequest): ByteArray =
                throw IOException("Offline license check cannot use network.")
        }
        val manager = DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
            .build(noNetworkCallback)
        val helper = OfflineLicenseHelper(manager, DrmSessionEventListener.EventDispatcher())
        try {
            val durations = helper.getLicenseDurationRemainingSec(keySetId)
            (durations.first ?: 0L) to (durations.second ?: 0L)
        } finally {
            runCatching { helper.release() }
        }
    }

    override suspend fun releaseOfflineLicense(keySetId: ByteArray) = withContext(Dispatchers.IO) {
        if (keySetId.isEmpty()) return@withContext
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching {
                val drm = MediaDrm(C.WIDEVINE_UUID)
                try {
                    drm.removeOfflineLicense(keySetId)
                } finally {
                    drm.release()
                }
            }
            return@withContext
        }
        runCatching {
            val noNetworkCallback = object : MediaDrmCallback {
                override fun executeProvisionRequest(uuid: UUID, request: ExoMediaDrm.ProvisionRequest): ByteArray =
                    throw IOException("Offline cleanup")

                override fun executeKeyRequest(uuid: UUID, request: ExoMediaDrm.KeyRequest): ByteArray =
                    throw IOException("Offline cleanup")
            }
            val manager = DefaultDrmSessionManager.Builder()
                .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                .build(noNetworkCallback)
            val helper = OfflineLicenseHelper(manager, DrmSessionEventListener.EventDispatcher())
            try {
                helper.releaseLicense(keySetId)
            } finally {
                helper.release()
            }
        }
        Unit
    }

    override suspend fun downloadSegments(
        prepared: HooplaOfflineDrmBackend.PreparedManifest,
        onProgress: (Long, Long) -> Unit,
    ): Long = withContext(Dispatchers.IO) {
        val request = prepared.downloadRequest as DownloadRequest
        val downloader = DashDownloader(request.toMediaItem(), writableCacheFactory)
        var maxDownloaded = 0L
        val reg = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) downloader.cancel()
        }
        try {
            downloader.download { contentLength, bytesDownloaded, _ ->
                maxDownloaded = maxOf(maxDownloaded, bytesDownloaded)
                onProgress(bytesDownloaded, contentLength.coerceAtLeast(0L))
            }
            maxDownloaded
        } catch (error: CancellationException) {
            throw error
        } catch (error: InterruptedException) {
            currentCoroutineContext().ensureActive()
            throw TransferFailure("Hoopla offline download was interrupted.", retryable = true, cause = error)
        } catch (error: Exception) {
            throw TransferFailure("Hoopla offline download failed. Check your connection and try again.", retryable = true, cause = error)
        } finally {
            reg?.dispose()
        }
    }

    override suspend fun removeSegments(titleId: String, manifestUrl: String) = withContext(Dispatchers.IO) {
        val request = DownloadRequest.Builder(titleId, Uri.parse(manifestUrl))
            .setMimeType(MimeTypes.APPLICATION_MPD)
            .build()
        runCatching { DashDownloader(request.toMediaItem(), cacheOnlyRemovalFactory).remove() }
        Unit
    }

    override fun wrapPlaybackDataSourceFactory(upstream: DataSource.Factory): DataSource.Factory =
        CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheWriteDataSinkFactory(null)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    companion object {
        private val caches = ConcurrentHashMap<String, SimpleCache>()

        private fun sharedCache(context: Context, dir: File): SimpleCache {
            dir.mkdirs()
            val key = dir.canonicalPath
            return caches[key] ?: synchronized(caches) {
                caches[key] ?: SimpleCache(
                    dir,
                    NoOpCacheEvictor(),
                    StandaloneDatabaseProvider(context),
                ).also { caches[key] = it }
            }
        }
    }
}

/**
 * Official Android Media3 `OfflineLicenseHelper` (`KEY_TYPE_OFFLINE`) + `DashDownloader`
 * into an app-private `SimpleCache`. Zero plaintext export, zero local decrypted files,
 * and automatic revocation/loan-expiry cleanup.
 */
@OptIn(UnstableApi::class)
internal class HooplaOfflineEngine internal constructor(
    private val account: HooplaAccount,
    private val detailFetcher: suspend (String) -> HooplaTitle,
    private val store: HooplaOfflineStore,
    private val backend: HooplaOfflineDrmBackend,
    private val licenseUrl: HttpUrl = HooplaPlayback.DEFAULT_LICENSE_URL,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    constructor(
        context: Context,
        account: HooplaAccount,
        detailFetcher: suspend (String) -> HooplaTitle,
        store: HooplaOfflineStore = HooplaOfflineStore(context.applicationContext),
    ) : this(
        account = account,
        detailFetcher = detailFetcher,
        store = store,
        backend = AndroidHooplaOfflineDrmBackend(context.applicationContext, store.cacheDir),
    )

    private val locks = ConcurrentHashMap<String, Mutex>()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun lockFor(titleId: String): Mutex = locks.computeIfAbsent(titleId) { Mutex() }

    fun currentAccountScope(): String? = account.session()?.let {
        HooplaOfflineStore.accountScope(it.userId, it.activePatronId)
    }

    fun hasReadyRecord(titleId: String): Boolean {
        val record = store.readRecord(titleId) ?: return false
        return record.ready && store.readKeySetId(titleId) != null
    }

    fun ownsOfflinePackage(idOrUri: String): Boolean {
        val trimmed = idOrUri.trim()
        if (trimmed.isEmpty()) return false
        HooplaPlayback.titleIdFromOfflineUri(trimmed)?.let { return true }
        if (HooplaIds.isValidTitleId(trimmed) && store.readRecord(trimmed) != null) return true
        return store.findByJobId(trimmed) != null
    }

    fun cachedChapters(titleId: String): List<AudioChapter>? {
        val chapters = store.readRecord(titleId)?.chapters?.takeIf { it.isNotEmpty() } ?: return null
        val ordered = chapters.sortedWith(compareBy<HooplaChapter> { it.ordinal }.thenBy { it.startSeconds })
        return ordered.mapIndexed { index, ch ->
            val nextStart = ordered.getOrNull(index + 1)?.let { Math.round(it.startSeconds * 1000.0).coerceAtLeast(0L) }
            ch.toAudioChapter(index, nextStart)
        }
    }

    fun wrapPlaybackDataSourceFactory(upstream: DataSource.Factory): DataSource.Factory =
        backend.wrapPlaybackDataSourceFactory(upstream)

    /**
     * Synchronous metadata + keySetId check used inside MediaSession item resolution.
     * Never hits the network.
     */
    fun readableForPlayback(
        titleId: String,
        expectedScope: String? = currentAccountScope(),
        atMs: Long = nowMs(),
    ): Pair<HooplaOfflineRecord, ByteArray> {
        val record = store.readRecord(titleId)
            ?: throw IllegalStateException("This offline Hoopla audiobook is unavailable. Download it again.")
        if (!record.ready) {
            throw IllegalStateException("This offline Hoopla download did not complete. Download it again.")
        }
        if (expectedScope == null || record.accountScope != expectedScope) {
            throw IllegalStateException("Sign in with the Hoopla account that downloaded this audiobook.")
        }
        if (record.dueAtEpochMs != null && atMs >= record.dueAtEpochMs) {
            throw IllegalStateException("This Hoopla loan has expired. Borrow it again to listen.")
        }
        val keySetId = store.readKeySetId(titleId)
            ?: throw IllegalStateException("This offline Hoopla license is missing. Download it again.")
        return record to keySetId
    }

    /**
     * Zero-network verification before offline playback: validates readiness, matching account/patron,
     * loan due date, and local `MediaDrm` offline license durations. Cleans up expired/revoked packages.
     */
    suspend fun verifyOfflineReadable(
        titleId: String,
        expectedScope: String? = currentAccountScope(),
        atMs: Long = nowMs(),
    ): HooplaOfflineRecord = lockFor(titleId).withLock {
        val record = store.readRecord(titleId)
            ?: throw IllegalStateException("This offline Hoopla audiobook is unavailable. Download it again.")
        if (!record.ready) {
            cleanupLocked(titleId, record)
            throw IllegalStateException("This offline Hoopla download did not finish. Download it again.")
        }
        if (expectedScope == null || record.accountScope != expectedScope) {
            throw IllegalStateException("Sign in with the Hoopla account and library card that downloaded this audiobook.")
        }
        if (record.dueAtEpochMs != null && atMs >= record.dueAtEpochMs) {
            cleanupLocked(titleId, record)
            throw IllegalStateException("This Hoopla loan has expired and the offline download was removed.")
        }
        val keySetId = store.readKeySetId(titleId)
        if (keySetId == null) {
            cleanupLocked(titleId, record)
            throw IllegalStateException("This offline Hoopla license is missing. Download it again.")
        }
        val (licenseSec, playbackSec) = runCatching { backend.licenseDurationsRemainingSec(keySetId) }
            .getOrElse { -1L to -1L }
        if (licenseSec <= 0L || playbackSec <= 0L) {
            cleanupLocked(titleId, record)
            throw IllegalStateException("This offline Hoopla license has expired and was removed. Stream online or download again.")
        }
        record
    }

    suspend fun download(
        jobId: String,
        payload: String,
        title: String,
        onStatus: (String, String?) -> Unit,
        onProgress: (Long, Long) -> Unit,
    ): DownloadedAudio {
        val (_, titleId) = HooplaOfflineReference.decode(payload)
        return lockFor(titleId).withLock {
            val session = account.session()
                ?: throw TransferFailure("Reconnect Hoopla before downloading for offline listening.", httpStatus = 401)
            val epoch = account.sessionGeneration()
            val scope = HooplaOfflineStore.accountScope(session.userId, session.activePatronId)

            val existing = store.readRecord(titleId)
            if (existing != null) {
                if (existing.ready && existing.accountScope == scope) {
                    val reusable = runCatching {
                        val dueOk = existing.dueAtEpochMs == null || nowMs() < existing.dueAtEpochMs
                        val key = store.readKeySetId(titleId)
                        val durations = if (dueOk && key != null) backend.licenseDurationsRemainingSec(key) else (-1L to -1L)
                        dueOk && key != null && durations.first > 0L && durations.second > 0L
                    }.getOrDefault(false)
                    if (reusable) {
                        return@withLock downloadedAsset(existing, title)
                    }
                }
                cleanupLocked(titleId, existing)
            }

            onStatus(TransferStates.RESOLVING, "Checking Hoopla loan")
            val detail = try {
                detailFetcher(titleId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (auth: SourceException.AuthRequired) {
                throw TransferFailure("Reconnect Hoopla before downloading.", httpStatus = auth.httpStatus)
            } catch (rate: SourceException.RateLimited) {
                throw TransferFailure("Hoopla is limiting requests. Try again later.", httpStatus = 429)
            } catch (error: Exception) {
                throw TransferFailure("Could not load Hoopla loan details. Check your connection.", retryable = true, cause = error)
            }

            val circulation = detail.circulation
                ?: throw TransferFailure("Borrow this audiobook on Hoopla before downloading for offline listening.")
            val mediaKey = detail.mediaKey?.takeIf { HooplaIds.isValidMediaKey(it) }
                ?: throw TransferFailure("Hoopla did not supply an offline stream for this audiobook.")
            val dueAtMs = HooplaOfflineStore.parseDueAtEpochMs(circulation.dueDate)
            if (dueAtMs != null && nowMs() >= dueAtMs) {
                throw TransferFailure("This Hoopla loan has expired. Borrow it again to download.")
            }

            val patronId = circulation.patronId ?: session.activePatronId
            val upfrontToken = try {
                account.upfrontAuthToken(mediaKey, circulation.id, patronId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (auth: SourceException.AuthRequired) {
                throw TransferFailure("Reconnect Hoopla before downloading.", httpStatus = auth.httpStatus)
            } catch (error: Exception) {
                throw TransferFailure("Could not authorize Hoopla offline playback. Try again.", retryable = true, cause = error)
            }
            if (epoch != account.sessionGeneration()) {
                throw TransferFailure("Hoopla account changed. Try again.")
            }

            val manifestUrl = HooplaIds.dashManifestUrl(mediaKey)
            onStatus(TransferStates.RESOLVING, "Preparing offline audiobook")
            val prepared = backend.prepareDashManifest(manifestUrl, titleId)
            if (!prepared.hasAudioDrm) {
                throw TransferFailure("Hoopla stream did not provide offline Widevine DRM metadata. Stream it while online instead.")
            }

            onStatus(TransferStates.RESOLVING, "Getting an offline playback license")
            val grant = HooplaPlaybackGrant(
                titleId = titleId,
                mediaKey = mediaKey,
                circulationId = circulation.id,
                patronId = patronId,
                upfrontAuthToken = upfrontToken,
                licenseUrl = licenseUrl.toString(),
                expiresAtMs = nowMs() + HooplaPlayback.GRANT_TTL_MS,
            )
            val keySetId = backend.acquireOfflineLicense(prepared, grant)
            val (licenseRemaining, playbackRemaining) = try {
                backend.licenseDurationsRemainingSec(keySetId)
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { runCatching { backend.releaseOfflineLicense(keySetId) } }
                throw cancelled
            } catch (_: Exception) {
                -1L to -1L
            }
            if (licenseRemaining <= 0L || playbackRemaining <= 0L) {
                withContext(NonCancellable) { runCatching { backend.releaseOfflineLicense(keySetId) } }
                throw TransferFailure(
                    "Hoopla did not grant an offline license for this title on this device. You can still stream it while online or download it in the Hoopla app.",
                )
            }

            val durationMs = maxOf(detail.durationSeconds * 1000L, prepared.durationMs)
            val pendingRecord = HooplaOfflineRecord(
                titleId = titleId,
                jobId = jobId,
                mediaKey = mediaKey,
                circulationId = circulation.id,
                patronId = patronId,
                accountScope = scope,
                manifestUrl = manifestUrl,
                dueAtEpochMs = dueAtMs,
                durationMs = durationMs,
                sizeBytes = 0L,
                chapters = detail.chapters,
                ready = false,
            )
            withContext(NonCancellable) {
                store.saveRecord(pendingRecord, keySetId)
            }

            val bytesDownloaded = try {
                currentCoroutineContext().ensureActive()
                onStatus(TransferStates.DOWNLOADING, "Downloading offline Hoopla audio")
                val bytes = backend.downloadSegments(prepared, onProgress)
                currentCoroutineContext().ensureActive()
                if (epoch != account.sessionGeneration()) {
                    throw TransferFailure("Hoopla account changed during download.")
                }
                bytes
            } catch (error: Throwable) {
                withContext(NonCancellable) {
                    cleanupLocked(titleId, pendingRecord)
                }
                throw error
            }

            val complete = pendingRecord.copy(ready = true, sizeBytes = bytesDownloaded)
            withContext(NonCancellable) {
                store.saveRecord(complete)
            }
            downloadedAsset(complete, title)
        }
    }

    suspend fun removeByTitle(titleId: String) {
        if (!HooplaIds.isValidTitleId(titleId)) return
        lockFor(titleId).withLock {
            cleanupLocked(titleId, store.readRecord(titleId))
        }
    }

    suspend fun removeByIdOrUri(idOrUri: String): String? {
        val trimmed = idOrUri.trim()
        if (trimmed.isEmpty()) return null
        val titleId = HooplaPlayback.titleIdFromOfflineUri(trimmed)
            ?: trimmed.takeIf { HooplaIds.isValidTitleId(it) && store.readRecord(it) != null }
            ?: store.findByJobId(trimmed)?.titleId
            ?: return null
        removeByTitle(titleId)
        return titleId
    }

    suspend fun removeAll() {
        val records = store.allRecords()
        records.forEach { record ->
            lockFor(record.titleId).withLock {
                cleanupLocked(record.titleId, record)
            }
        }
        store.clearAll()
    }

    fun clearFastAndLaunchCleanup() {
        val records = store.allRecords()
        val keySets = records.mapNotNull { rec ->
            store.readKeySetId(rec.titleId)?.let { rec to it }
        }
        store.clearAll()
        cleanupScope.launch {
            keySets.forEach { (record, keySetId) ->
                runCatching { backend.releaseOfflineLicense(keySetId) }
                runCatching { backend.removeSegments(record.titleId, record.manifestUrl) }
            }
        }
    }

    private suspend fun cleanupLocked(titleId: String, record: HooplaOfflineRecord?) {
        val keySetId = store.readKeySetId(titleId)
        if (keySetId != null) {
            runCatching { backend.releaseOfflineLicense(keySetId) }
        }
        if (record != null) {
            runCatching { backend.removeSegments(titleId, record.manifestUrl) }
        }
        store.delete(titleId)
    }

    private fun downloadedAsset(record: HooplaOfflineRecord, title: String) = DownloadedAudio(
        uri = HooplaPlayback.offlineUri(record.titleId),
        name = title.ifBlank { "Hoopla audiobook" },
        mimeType = MimeTypes.APPLICATION_MPD,
        offlinePackage = true,
        durationMs = record.durationMs,
        sizeBytes = record.sizeBytes,
    )
}
