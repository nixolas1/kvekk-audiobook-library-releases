package app.mybooks.downloads

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * HLS / DASH VOD download through Media3's DownloadManager into an app-private [SimpleCache].
 *
 * The result is an *offline package* (manifest + segments in the cache). It is playable only
 * through [playbackDataSourceFactory] and is never exported as an M4B/MP3 file.
 * Live streams, DRM and video-only streams are rejected.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class StreamEngine(private val context: Context, private val dir: File) {
    class Snapshot(val state: Int, val bytes: Long, val totalBytes: Long, val percent: Float, val failed: Boolean)

    private val lock = Any()
    private val db by lazy { StandaloneDatabaseProvider(context) }
    private val cache: SimpleCache by lazy {
        synchronized(lock) { SimpleCache(File(dir, "stream-cache").also { it.mkdirs() }, NoOpCacheEvictor(), db) }
    }
    private val upstream by lazy {
        DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(20_000).setReadTimeoutMs(30_000).setAllowCrossProtocolRedirects(false)
    }
    private var manager: DownloadManager? = null

    /** Cache-first factory for the player. It falls back to the network for anything not downloaded. */
    fun playbackDataSourceFactory(): DataSource.Factory =
        CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /** Must run on the main thread: the DownloadManager is bound to the looper that created it. */
    private fun mgr(): DownloadManager = manager ?: run {
        // Nothing may start by itself after a process restart: only explicit user actions resume.
        runCatching { DefaultDownloadIndex(db).setStopReason(STOP_PAUSED) }
        DownloadManager(context, db, cache, upstream, Executors.newFixedThreadPool(2)).also {
            it.maxParallelDownloads = 2
            manager = it
        }
    }

    /** Starts (or restarts) the download for [id]. Prepares the manifest first. */
    suspend fun start(id: String, url: String, kind: TransferKind) = withContext(Dispatchers.Main.immediate) {
        val m = mgr()
        val existing = m.downloadIndex.getDownload(id)
        if (existing != null && existing.state != Download.STATE_FAILED && existing.state != Download.STATE_REMOVING) {
            m.setStopReason(id, Download.STOP_REASON_NONE)
            m.resumeDownloads()
            return@withContext
        }
        if (existing != null) m.removeDownload(id)
        val request = prepare(id, url, kind)
        m.addDownload(request, Download.STOP_REASON_NONE)
        m.resumeDownloads()
    }

    @Suppress("DEPRECATION")
    private suspend fun prepare(id: String, url: String, kind: TransferKind) =
        suspendCancellableCoroutine { cont ->
            val item = MediaItem.Builder().setUri(Uri.parse(url))
                .setMimeType(if (kind == TransferKind.HLS) MimeTypes.APPLICATION_M3U8 else MimeTypes.APPLICATION_MPD)
                .build()
            val params = DownloadHelper.getDefaultTrackSelectorParameters(context).buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
            val helper = DownloadHelper.forMediaItem(item, params, DefaultRenderersFactory(context), upstream)
            cont.invokeOnCancellation { helper.release() }
            helper.prepare(object : DownloadHelper.Callback {
                override fun onPrepared(helper: DownloadHelper, tracksInfoAvailable: Boolean) {
                    try {
                        val live = when (val man = helper.manifest) {
                            is HlsManifest -> !man.mediaPlaylist.hasEndTag
                            is DashManifest -> man.dynamic
                            else -> false
                        }
                        val tracks = if (helper.periodCount > 0) helper.getTracks(0) else null
                        val protectedAudio = (0 until helper.periodCount).any { period ->
                            helper.getTracks(period).groups.any { group ->
                                group.type == C.TRACK_TYPE_AUDIO && (0 until group.length).any { index ->
                                    group.getTrackFormat(index).drmInitData != null
                                }
                            }
                        }
                        when {
                            live -> fail(TransferFailure("Live streams cannot be downloaded; only finished (VOD) streams."))
                            protectedAudio -> fail(TransferFailure("This stream requires a DRM license; protected downloads are not supported."))
                            tracks != null && !tracks.containsType(C.TRACK_TYPE_AUDIO) ->
                                fail(TransferFailure("The stream has no audio track the player can use."))
                            else -> {
                                val req = helper.getDownloadRequest(id, null)
                                helper.release()
                                cont.resume(req)
                            }
                        }
                    } catch (e: Exception) {
                        fail(TransferFailure("The stream could not be prepared.", cause = e))
                    }
                }

                override fun onPrepareError(helper: DownloadHelper, e: IOException) {
                    helper.release()
                    cont.resumeWithException(TransferFailure("The stream could not be opened (offline, expired link or protected content).", cause = e))
                }

                private fun fail(e: TransferFailure) {
                    helper.release()
                    cont.resumeWithException(e)
                }
            })
        }

    suspend fun snapshot(id: String): Snapshot? = withContext(Dispatchers.Main.immediate) {
        val m = manager ?: return@withContext null
        val d = m.currentDownloads.firstOrNull { it.request.id == id }
            ?: runCatching { m.downloadIndex.getDownload(id) }.getOrNull()
            ?: return@withContext null
        Snapshot(
            d.state, d.bytesDownloaded, d.contentLength.coerceAtLeast(0),
            d.percentDownloaded, d.state == Download.STATE_FAILED,
        )
    }

    suspend fun pause(id: String) = withContext(Dispatchers.Main.immediate) {
        manager?.setStopReason(id, STOP_PAUSED)
        Unit
    }

    suspend fun packageExists(id: String): Boolean = withContext(Dispatchers.Main.immediate) { mgr().downloadIndex.getDownload(id) != null }

    suspend fun remove(id: String) {
        withContext(Dispatchers.Main.immediate) { mgr().removeDownload(id) }
        check(kotlinx.coroutines.withTimeoutOrNull(30_000) {
            while (packageExists(id)) kotlinx.coroutines.delay(100)
            true
        } == true) { "The offline download is still being removed. Try again shortly." }
    }

    companion object {
        const val STOP_PAUSED = 1
    }
}
