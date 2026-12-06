package app.mybooks.downloads.audible

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DefaultDrmSessionManagerProvider
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallback
import app.mybooks.downloads.DownloadedAudio
import app.mybooks.downloads.NativeProtectedAudioEngine
import app.mybooks.downloads.TransferFailure
import app.mybooks.downloads.TransferStates
import app.mybooks.playback.AudioChapter
import app.mybooks.sources.SourceException
import app.mybooks.sources.audible.AudibleDownloadException
import app.mybooks.sources.audible.AudibleWidevineDownload
import app.mybooks.sources.auth.AndroidSecretStore
import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Native, app-private xHE-AAC acquisition. Ordinary M4B downloads and their data remain independent. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AudibleOfflineEngine(
    context: Context,
    private val resolve: suspend (String) -> AudibleWidevineDownload?,
    private val requestLicense: suspend (String, ByteArray, String) -> ByteArray,
    private val currentAccountScope: () -> String?,
    http: OkHttpClient = OkHttpClient(),
    secrets: SecretStore = AndroidSecretStore(context.applicationContext),
    private val enabled: () -> Boolean = { NativeAudiblePreference.get(context).enabled },
    private val allowAacLc: Boolean = false,
) : NativeProtectedAudioEngine {
    private val store = AudibleOfflinePackageStore(File(context.applicationContext.noBackupFilesDir, "audible-offline"), secrets)
    private val transport = NativeAudioHttp(http)
    private val locks = ConcurrentHashMap<String, Mutex>()
    private fun lock(id: String) = locks.computeIfAbsent(NativeAudioPolicy.jobId(id)) { Mutex() }
    private fun platform(asin: String, scope: String) = NativeWidevinePlatform(
        requestLicense = { challenge -> requestLicense(asin, challenge, scope) },
        provision = { url, data -> nativeAudioStep(NativeAudioStep.PROVISION) { transport.provision(url, data) } })

    override suspend fun tryDownload(id: String, locator: String, title: String,
        onStatus: (String, String?) -> Unit, onProgress: (Long, Long) -> Unit): DownloadedAudio? = lock(id).withLock {
        val normalized = NativeAudioPolicy.jobId(id)
        val choice = app.mybooks.sources.audible.AudibleAudioChoice.parse(locator)
        withContext(Dispatchers.IO) {
            try {
                val committed = store.folder(normalized).exists()
                val pending = store.pendingStages(normalized).any { store.pending(it) != null }
                if (!NativeAudioPolicy.shouldTryNative(choice?.enhanced ?: enabled(), committed, pending)) return@withContext null
                val supportsXhe = NativeWidevinePlatform.supportsXheDecoder()
                if (allowAacLc) {
                    if (!NativeWidevinePlatform.supported()) return@withContext null
                } else {
                    if (!supportsXhe) return@withContext null
                }
                store.read(normalized)?.let { existing ->
                    requireAccount(existing.accountScope)
                    requireUsable(platform(existing.asin, existing.accountScope).durations(existing.keySetId))
                    return@withContext asset(existing, title)
                }
                if (store.folder(normalized).exists()) throw TransferFailure("This native download needs repair. Remove its download before trying again.")
                onStatus(TransferStates.RESOLVING, if (allowAacLc) "Checking protected audio" else "Checking higher-quality native audio")
                if (choice == null) throw TransferFailure("This audiobook has no valid source reference.")
                val offer = resolve(choice.asin) ?: return@withContext null
                requireAccount(offer.accountScope)
                // Unless running in DRM-only distribution mode, AAC-LC stays a portable M4B rather than DRM-only.
                if (!NativeAudioPolicy.eligible(offer.codec, 0, allowAacLc = allowAacLc, allowXhe = supportsXhe)) return@withContext null
                val (manifestUrl, bytes) = nativeAudioStep(NativeAudioStep.MANIFEST) { transport.manifest(offer.manifestUrl) }
                val selected = SingleFileDash.parse(manifestUrl, bytes, allowAacLc = allowAacLc, allowXhe = supportsXhe)
                val identity = NativeAudioPolicy.digest("${offer.representationIdentity}|${selected.identity}".toByteArray())
                val native = platform(offer.asin, offer.accountScope)
                val stages = store.pendingStages(normalized)
                var stage: File? = null
                var record: AudibleOfflinePackageStore.Record? = null
                for (candidate in stages) {
                    val pending = store.pending(candidate)
                    val sameRepresentation = pending != null && pending.accountScope == offer.accountScope && pending.identity == identity
                    // A failed status query does not prove the saved grant is invalid. Keep its
                    // ciphertext and journal intact so a later Resume can retry the query.
                    val grantUsable = if (stage == null && sameRepresentation)
                        nativeAudioStep(NativeAudioStep.LICENSE) { usable(native.durations(pending!!.keySetId)) }
                    else false
                    if (grantUsable) {
                        stage = candidate; record = pending
                    } else cleanupStage(candidate)
                }
                val working = stage ?: store.stage(normalized)
                try {
                    if (record == null) {
                        onStatus(TransferStates.RESOLVING, "Getting an offline playback license")
                        nativeAudioStep(NativeAudioStep.LICENSE) {
                            native.acquire(selected.initData, "audio/mp4") { keySetId ->
                                record = AudibleOfflinePackageStore.Record(normalized, offer.asin, offer.accountScope, identity,
                                    selected.format.codecs.orEmpty(), keySetId, offer.durationMs,
                                    offer.chapters.map { AudioChapter(it.title, 0, it.startMs, it.endMs) })
                                store.savePending(working, record!!)
                            }
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    requireAccount(offer.accountScope)
                    val pending = record ?: throw IOException("No native offline grant")
                    onStatus(TransferStates.DOWNLOADING, "Downloading higher-quality audio; pause keeps downloaded data")
                    val media = File(working, "media.mp4")
                    val length = nativeAudioStep(NativeAudioStep.DOWNLOAD) { transport.download(selected.url, media, onProgress) }
                    currentCoroutineContext().ensureActive()
                    onStatus(TransferStates.PROCESSING, "Checking native offline playback")
                    val minSampleRate = if (allowAacLc) 16_000 else 32_000
                    val decoded = nativeAudioStep(NativeAudioStep.DECODE) { native.probe(media, pending.keySetId, minSampleRate) }
                    if (!NativeAudioPolicy.decodedAudioAllowed(decoded.audioObjectType, allowAacLc = allowAacLc, allowXhe = supportsXhe)) throw NativeAudioUnsupported()
                    requireAccount(pending.accountScope)
                    currentCoroutineContext().ensureActive()
                    val complete = pending.copy(bytes = length, decodedSampleRate = decoded.sampleRate,
                        decodedChannels = decoded.channels, durationMs = decoded.durationMs ?: pending.durationMs)
                    // Metadata + opaque grant remain recoverable if the process stops between rename and pointer write.
                    withContext(NonCancellable) { store.commit(working, complete) }
                    currentCoroutineContext().ensureActive()
                    asset(complete, title)
                } catch (error: NativeAudioUnsupported) {
                    if (working.exists()) withContext(NonCancellable) { cleanupStage(working) }
                    throw error
                } catch (error: Throwable) {
                    // A pause/network failure retains identity-bound ciphertext and grant. A cancellation of the
                    // transfer itself calls remove explicitly; a later Resume resolves/validates identity again.
                    if (working.exists() && store.pending(working) == null) withContext(NonCancellable) { store.discard(working) }
                    throw error
                }
            } catch (_: NativeAudioUnsupported) { null }
            catch (error: CancellationException) { throw error }
            catch (error: TransferFailure) { throw error }
            catch (error: AudibleDownloadException) { throw TransferFailure(error.reason.message) }
            catch (error: SourceException.AuthRequired) {
                throw TransferFailure(if (error.httpStatus == 403) "Audio provider did not authorize this protected download."
                    else "Reconnect Audible before resuming this download.", httpStatus = error.httpStatus)
            }
            catch (_: SourceException.RateLimited) { throw TransferFailure("Audible is limiting requests. Wait before trying again.", httpStatus = 429) }
            catch (_: Exception) { throw TransferFailure("Native audio could not be prepared. Retry; downloaded data is kept.", retryable = true) }
        }
    }

    /** Presence is filesystem evidence, independent of sign-in or DRM validity. */
    fun packageExists(uri: String): Boolean {
        val id = NativeAudioPolicy.id(uri) ?: error("Invalid protected offline package reference")
        return store.folder(id).exists() || store.pendingStages(id).isNotEmpty()
    }

    fun owns(uri: String): Boolean = NativeAudioPolicy.id(uri) != null

    /** Resolve only inside the service. Library/backup records keep the opaque package URI. */
    fun playbackMediaItem(item: MediaItem): MediaItem {
        val id = item.localConfiguration?.uri?.toString()?.let(NativeAudioPolicy::id) ?: return item
        val record = readable(id)
        return item.buildUpon().setUri(Uri.fromFile(store.media(id))).setMimeType("audio/mp4")
            .setCustomCacheKey("audible-offline:$id")
            .setDrmConfiguration(MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID).setKeySetId(record.keySetId).build()).build()
    }

    fun drmSessionManagerProvider(): DrmSessionManagerProvider {
        val ordinary = DefaultDrmSessionManagerProvider()
        return DrmSessionManagerProvider { item ->
            val key = item.localConfiguration?.customCacheKey
            val id = key?.takeIf { it.startsWith("audible-offline:") }?.substringAfter(':')
            if (id == null) ordinary.get(item) else {
                val record = readable(id)
                // Playback never sends an invisible re-license request. Explicit renew() atomically persists
                // a possibly changed opaque key-set identifier; near-expiry/expired grants ask to reconnect.
                val callback = object : MediaDrmCallback {
                    override fun executeProvisionRequest(uuid: UUID, request: ExoMediaDrm.ProvisionRequest): ByteArray =
                        throw IOException("Connect to renew this audiobook's offline license.")
                    override fun executeKeyRequest(uuid: UUID, request: ExoMediaDrm.KeyRequest): ByteArray =
                        throw IOException("Connect to renew this audiobook's offline license.")
                }
                DefaultDrmSessionManager.Builder().setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                    .build(callback).also { it.setMode(DefaultDrmSessionManager.MODE_PLAYBACK, record.keySetId) }
            }
        }
    }

    fun chapters(uri: String): List<AudioChapter> = NativeAudioPolicy.id(uri)?.let { id ->
        runCatching { readable(id).chapters }.getOrDefault(emptyList())
    }.orEmpty()

    override suspend fun remove(id: String) = lock(NativeAudioPolicy.id(id) ?: id).withLock {
        withContext(Dispatchers.IO) {
            val normalized = NativeAudioPolicy.id(id) ?: NativeAudioPolicy.jobId(id)
            store.read(normalized)?.let { record -> platform(record.asin, record.accountScope).remove(record.keySetId) }
            store.pendingStages(normalized).forEach { cleanupStage(it) }
            store.forget(normalized)
        }
    }

    suspend fun renew(uri: String): Boolean {
        val id = NativeAudioPolicy.id(uri) ?: return false
        return lock(id).withLock { withContext(Dispatchers.IO) {
            val record = readable(id)
            platform(record.asin, record.accountScope).renew(record.keySetId) { updated -> store.update(record.copy(keySetId = updated)) }
            true
        } }
    }

    /** Call before explicit Play/Resume, including system media-card resumes. No network for healthy grants. */
    suspend fun ensurePlayback(uri: String): Boolean {
        val id = NativeAudioPolicy.id(uri) ?: return false
        return lock(id).withLock { withContext(Dispatchers.IO) {
            val record = readable(id)
            val native = platform(record.asin, record.accountScope)
            val remaining = native.durations(record.keySetId)
            if (listOfNotNull(remaining.first, remaining.second).any { it <= 120 }) {
                native.renew(record.keySetId) { updated -> store.update(record.copy(keySetId = updated)) }
            }
            true
        } }
    }

    private suspend fun cleanupStage(stage: File) {
        store.pending(stage)?.let { record -> platform(record.asin, record.accountScope).remove(record.keySetId) }
        store.discard(stage)
    }
    private fun readable(id: String): AudibleOfflinePackageStore.Record {
        val record = runCatching { store.read(id) }.getOrNull()
            ?: throw IOException("This native audiobook is unavailable. Download it again.")
        requireAccount(record.accountScope)
        return record
    }
    private fun requireAccount(scope: String) {
        if (currentAccountScope() != scope) throw TransferFailure("Reconnect the Audible account that downloaded this audiobook.")
    }
    private fun usable(durations: Pair<Long?, Long?>) = listOfNotNull(durations.first, durations.second).all { it > 0 }
    private fun requireUsable(durations: Pair<Long?, Long?>) {
        if (!usable(durations)) throw TransferFailure("Connect to renew this audiobook's offline license.")
    }
    private fun asset(record: AudibleOfflinePackageStore.Record, title: String) = DownloadedAudio(
        NativeAudioPolicy.uri(record.id), "$title (native offline audio)", "audio/mp4", offlinePackage = true,
        durationMs = record.durationMs ?: 0, sizeBytes = record.bytes)
}
