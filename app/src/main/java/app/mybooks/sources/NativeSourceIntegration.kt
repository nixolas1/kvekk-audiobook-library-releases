package app.mybooks.sources

import androidx.media3.datasource.DataSource
import app.mybooks.data.Book
import app.mybooks.downloads.DownloadCoordinator
import app.mybooks.downloads.DownloadedAudio
import app.mybooks.downloads.HttpFileInput
import app.mybooks.playback.AudioChapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException

/** Native adapters opt into individual capabilities; this is not a manifest/runtime extension. */
data class NativeSourceIntegration(
    val sourceId: String,
    val catalog: CatalogSource? = null,
    val catalogImport: NativeCatalogImport? = null,
    val downloads: NativeDownloadCapability? = null,
    val playback: NativePlaybackCapability? = null,
    val lifecycle: NativeSourceLifecycle? = null,
    val playbackDataSources: Map<String, DataSource.Factory> = emptyMap(),
    val offlineDownloads: NativeOfflineDownloadCapability? = null,
    val drmPlayback: NativeDrmPlayback? = null,
)
interface NativeCatalogImport { suspend fun importCatalog(book: CatalogBook): Book }
interface NativeDownloadCapability {
    suspend fun enqueue(book: Book, transfers: DownloadCoordinator): String
    suspend fun resolveFiles(payload: String): List<HttpFileInput>
    suspend fun attachDownloaded(payload: String, assets: List<DownloadedAudio>)
    suspend fun attachDownloaded(payload: String, assets: List<DownloadedAudio>, jobId: String) { attachDownloaded(payload, assets) }
}
interface NativeOfflineDownloadCapability {
    suspend fun enqueue(book: Book, transfers: DownloadCoordinator): String
    suspend fun download(
        jobId: String,
        payload: String,
        title: String,
        onStatus: (String, String?) -> Unit,
        onProgress: (Long, Long) -> Unit,
    ): DownloadedAudio
    suspend fun attachDownloaded(payload: String, asset: DownloadedAudio, jobId: String)
    suspend fun removeOffline(idOrUri: String)
    fun ownsOfflinePackage(idOrUri: String): Boolean
}
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
interface NativeDrmPlayback {
    fun ownsProtectedUri(uri: String): Boolean
    fun playbackMediaItem(item: androidx.media3.common.MediaItem): androidx.media3.common.MediaItem?
    fun drmSessionManager(item: androidx.media3.common.MediaItem): androidx.media3.exoplayer.drm.DrmSessionManager?
    fun wrapPlaybackDataSourceFactory(upstream: androidx.media3.datasource.DataSource.Factory): androidx.media3.datasource.DataSource.Factory = upstream
}
interface NativePlaybackCapability {
    suspend fun prepare(book: Book): Book
    suspend fun chapters(book: Book): List<AudioChapter>?
    suspend fun record(event: NativePlaybackEvent)
}
fun interface NativeSourceLifecycle { fun start(scope: CoroutineScope) }

/** Captured on the playback looper. Listening elapsed is independent of seeks/media position. */
data class NativePlaybackEvent(
    val bookId: String, val track: Int, val position: Long,
    val finished: Boolean? = null, val intent: String = "listening", val listenedMs: Long = 0,
    val eventAt: Long, val startTrack: Int? = null, val startPosition: Long? = null, val startedAt: Long? = null,
)

class NativeSourceRegistry(integrations: List<NativeSourceIntegration>) {
    val all: List<NativeSourceIntegration> = integrations.map { it.copy(playbackDataSources = it.playbackDataSources.toMap()) }
    private val byId = all.associateBy { it.sourceId }
    init {
        require(byId.size == all.size && all.all { it.sourceId.matches(Regex("[a-z0-9][a-z0-9._-]{1,63}")) }) { "Invalid native source registration" }
        require(all.all { it.catalog == null || it.catalog.info.id == it.sourceId }) { "Native catalog identity does not match its registration" }
        val schemes = all.flatMap { it.playbackDataSources.keys }
        require(schemes.distinct().size == schemes.size && schemes.all { it.matches(Regex("[a-z][a-z0-9+.-]*")) && it !in CORE_SCHEMES }) { "Duplicate or invalid playback scheme" }
    }
    operator fun get(sourceId: String?): NativeSourceIntegration? = sourceId?.let { byId[it] }
    fun playback(book: Book): NativePlaybackCapability? = get(book.sourceId)?.playback
    val playbackDataSources: Map<String, DataSource.Factory> get() = all.flatMap { it.playbackDataSources.entries }.associate { it.toPair() }
    fun start(scope: CoroutineScope): Set<String> = all.mapNotNull { source ->
        try { source.lifecycle?.start(scope); null }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { source.sourceId }
    }.toSet()
    companion object {
        private val CORE_SCHEMES = setOf("file", "content", "http", "https", "data", "asset", "android.resource", "rawresource", "rtmp", "rtsp", "udp", "audible-offline")
    }

    private fun downloadReference(locator: String): Pair<NativeDownloadCapability, String>? {
        val source = get(locator.substringBefore(':')) ?: return null
        require(locator.length <= 300 && ':' in locator) { "Invalid native source reference" }
        val payload = locator.substringAfter(':')
        require(payload.isNotBlank() && payload.none { it.isISOControl() }) { "Invalid native source reference" }
        return (source.downloads ?: error("This native source cannot download files")) to payload
    }
    /** Registered native references fail closed; only unregistered sources use the existing resolver. */
    suspend fun resolveFiles(locator: String, fallback: suspend (String) -> List<HttpFileInput>): List<HttpFileInput> {
        val (capability, payload) = downloadReference(locator) ?: return fallback(locator)
        return capability.resolveFiles(payload)
    }
    suspend fun attachDownloaded(locator: String, assets: List<DownloadedAudio>, jobId: String? = null): Boolean {
        val (capability, payload) = downloadReference(locator) ?: return false
        if (jobId == null) capability.attachDownloaded(payload, assets) else capability.attachDownloaded(payload, assets, jobId)
        return true
    }

    private fun offlineReference(locator: String): Pair<NativeOfflineDownloadCapability, String>? {
        val source = get(locator.substringBefore(':')) ?: return null
        require(locator.length <= 300 && ':' in locator) { "Invalid native source reference" }
        val payload = locator.substringAfter(':')
        require(payload.isNotBlank() && payload.none { it.isISOControl() }) { "Invalid native source reference" }
        return (source.offlineDownloads ?: error("This native source cannot download offline packages")) to payload
    }

    suspend fun downloadOffline(
        jobId: String,
        locator: String,
        title: String,
        onStatus: (String, String?) -> Unit,
        onProgress: (Long, Long) -> Unit,
    ): DownloadedAudio {
        val (capability, payload) = offlineReference(locator)
            ?: throw IllegalArgumentException("Unsupported offline DRM source reference.")
        return capability.download(jobId, payload, title, onStatus, onProgress)
    }

    suspend fun attachOffline(locator: String, asset: DownloadedAudio, jobId: String): Boolean {
        val (capability, payload) = offlineReference(locator) ?: return false
        capability.attachDownloaded(payload, asset, jobId)
        return true
    }

    suspend fun removeOffline(idOrUri: String): Boolean {
        val capability = all.firstNotNullOfOrNull { source ->
            source.offlineDownloads?.takeIf { cap -> cap.ownsOfflinePackage(idOrUri) }
        } ?: return false
        capability.removeOffline(idOrUri)
        return true
    }

    fun ownsProtectedUri(uri: String): Boolean = all.any { it.drmPlayback?.ownsProtectedUri(uri) == true }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun resolvePlaybackMediaItem(item: androidx.media3.common.MediaItem): androidx.media3.common.MediaItem =
        all.firstNotNullOfOrNull { it.drmPlayback?.playbackMediaItem(item) } ?: item

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun drmSessionManager(item: androidx.media3.common.MediaItem): androidx.media3.exoplayer.drm.DrmSessionManager? =
        all.firstNotNullOfOrNull { it.drmPlayback?.drmSessionManager(item) }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun wrapPlaybackDataSourceFactory(upstream: androidx.media3.datasource.DataSource.Factory): androidx.media3.datasource.DataSource.Factory =
        all.mapNotNull { it.drmPlayback }.fold(upstream) { acc, cap -> cap.wrapPlaybackDataSourceFactory(acc) }
}
