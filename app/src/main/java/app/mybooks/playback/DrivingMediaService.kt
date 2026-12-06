package app.mybooks.playback

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.media.MediaBrowserServiceCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Car-only presentation; the Media3 service remains the sole player and progress owner. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class DrivingMediaService : MediaBrowserServiceCompat() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var carSession: MediaSessionCompat
    private lateinit var browserFuture: ListenableFuture<MediaBrowser>
    private var browser: MediaBrowser? = null
    private var chapterState = Bundle.EMPTY
    private var queueBook: String? = null
    private var queueTitles: List<String> = emptyList()
    private val hostTrust by lazy { DrivingHostTrust(this) }

    override fun onCreate() {
        super.onCreate()
        carSession = MediaSessionCompat(this, "Kvekk driving").apply {
            setCallback(CarControls())
            setQueueTitle("Chapters")
        }
        sessionToken = carSession.sessionToken
        browserFuture = MediaBrowser.Builder(this, SessionToken(this, ComponentName(this, AudioService::class.java)))
            .setConnectionHints(Bundle().apply { putBoolean(DrivingBridgeCommands.BRIDGE_HINT, true) }).buildAsync()
        scope.launch {
            try {
                browser = browserFuture.awaitValue()
                while (isActive) {
                    try { refreshState() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { publishUnavailable() }
                    delay(1000)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { publishUnavailable() }
        }
    }

    private fun trusted(packageName: String, uid: Int): Boolean = hostTrust.allows(packageName, uid)

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot? {
        if (!trusted(clientPackageName, clientUid)) return null
        grantUriPermission(clientPackageName, DrivingArtworkProvider.rootUri(),
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        carSession.isActive = true
        return BrowserRoot(DrivingCatalog.ROOT_ID, Bundle.EMPTY)
    }

    private fun authorizedBrowser(): Boolean = currentBrowserInfo.let {
        trusted(it.packageName, it.uid) || drivingFrameworkBrowseAllowed(android.os.Build.VERSION.SDK_INT,
            it.packageName, it.uid)
    }

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowserCompat.MediaItem>>) {
        onLoadChildren(parentId, result, Bundle.EMPTY)
    }

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowserCompat.MediaItem>>, options: Bundle) {
        if (!authorizedBrowser()) { result.sendResult(null); return }
        result.detach()
        scope.launch {
            try {
                val page = options.getInt(MediaBrowserCompat.EXTRA_PAGE, 0).coerceAtLeast(0)
                val size = options.getInt(MediaBrowserCompat.EXTRA_PAGE_SIZE, 1000).coerceIn(1, 1000)
                val response = browserFuture.awaitValue().getChildren(parentId, page, size, null).awaitValue()
                result.sendResult(response.value?.map(::browseItem)?.toMutableList())
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { result.sendResult(null) }
        }
    }

    override fun onLoadItem(itemId: String, result: Result<MediaBrowserCompat.MediaItem>) {
        if (!authorizedBrowser()) { result.sendResult(null); return }
        result.detach()
        scope.launch {
            try { result.sendResult(browserFuture.awaitValue().getItem(itemId).awaitValue().value?.let(::browseItem)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { result.sendResult(null) }
        }
    }

    override fun onSearch(query: String, extras: Bundle?, result: Result<MutableList<MediaBrowserCompat.MediaItem>>) {
        if (!authorizedBrowser()) { result.sendResult(null); return }
        result.detach()
        scope.launch {
            try {
                val controller = browserFuture.awaitValue()
                controller.search(query, null).awaitValue()
                result.sendResult(controller.getSearchResult(query, 0, 1000, null).awaitValue().value?.map(::browseItem)?.toMutableList())
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { result.sendResult(null) }
        }
    }

    private fun browseItem(item: MediaItem): MediaBrowserCompat.MediaItem {
        val metadata = item.mediaMetadata
        return MediaBrowserCompat.MediaItem(MediaDescriptionCompat.Builder().setMediaId(item.mediaId)
            .setTitle(metadata.title).setSubtitle(metadata.subtitle ?: metadata.artist).setDescription(metadata.description)
            .setIconUri(metadata.artworkUri).setExtras(metadata.extras).build(),
            if (metadata.isBrowsable == true) MediaBrowserCompat.MediaItem.FLAG_BROWSABLE else MediaBrowserCompat.MediaItem.FLAG_PLAYABLE)
    }

    private suspend fun refreshState() {
        val controller = browser ?: return
        val response = controller.sendCustomCommand(DrivingBridgeCommands.state, Bundle.EMPTY).awaitValue()
        chapterState = response.extras
        val bookId = chapterState.getString(DrivingBridgeCommands.BOOK_ID).orEmpty()
        val titles = chapterState.getStringArrayList(DrivingBridgeCommands.CHAPTER_TITLES).orEmpty()
        if (bookId != queueBook || titles != queueTitles) {
            queueBook = bookId; queueTitles = titles.toList()
            carSession.setQueue(titles.mapIndexed { index, title -> MediaSessionCompat.QueueItem(
                MediaDescriptionCompat.Builder().setMediaId("chapter:$index").setTitle(title).build(), index.toLong()) })
        }
        val index = chapterState.getInt(DrivingBridgeCommands.CHAPTER_INDEX, -1)
        val source = controller.mediaMetadata
        val percent = chapterState.getInt(DrivingBridgeCommands.BOOK_PERCENT, -1)
        val chapter = titles.getOrNull(index)
        val subtitle = listOfNotNull(chapter, percent.takeIf { it >= 0 }?.let { "$it% of book" }).joinToString(" · ")
        carSession.setMetadata(MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, bookId)
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, source.title?.toString())
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, source.title?.toString())
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, subtitle.ifBlank { source.artist?.toString().orEmpty() })
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, subtitle)
            .putString(MediaMetadataCompat.METADATA_KEY_AUTHOR, source.writer?.toString())
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI, bookId.takeIf(String::isNotBlank)?.let { DrivingArtworkProvider.contentUri(it).toString() })
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, chapterState.getLong(DrivingBridgeCommands.DURATION_MS, 0))
            .build())
        val state = when {
            controller.playbackState == Player.STATE_BUFFERING -> PlaybackStateCompat.STATE_BUFFERING
            controller.playbackState == Player.STATE_ENDED -> PlaybackStateCompat.STATE_STOPPED
            controller.isPlaying -> PlaybackStateCompat.STATE_PLAYING
            bookId.isNotBlank() -> PlaybackStateCompat.STATE_PAUSED
            else -> PlaybackStateCompat.STATE_NONE
        }
        val intervals = SeekPreference.get(this).current
        carSession.setPlaybackState(PlaybackStateCompat.Builder().setActions(ACTIONS)
            .setState(state, chapterState.getLong(DrivingBridgeCommands.POSITION_MS, 0), controller.playbackParameters.speed, SystemClock.elapsedRealtime())
            .addCustomAction(SystemMediaControls.rewind.customAction, "Rewind ${intervals.backSeconds}s",
                SystemMediaControls.seekIcon(intervals.backSeconds, false))
            .addCustomAction(SystemMediaControls.forward.customAction, "Forward ${intervals.forwardSeconds}s",
                SystemMediaControls.seekIcon(intervals.forwardSeconds, true))
            .setActiveQueueItemId(index.toLong()).build())
    }

    private fun publishUnavailable() { carSession.setPlaybackState(PlaybackStateCompat.Builder()
        .setState(PlaybackStateCompat.STATE_ERROR, 0, 0f).setErrorMessage("Open Kvekk on your phone to restore playback.").build()) }

    private fun command(action: suspend (MediaBrowser) -> Unit) {
        val caller = carSession.currentControllerInfo ?: return
        if (!trusted(caller.packageName, caller.uid)) return
        scope.launch {
            try { action(browserFuture.awaitValue()); refreshState() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { publishUnavailable() }
        }
    }

    private fun seekChapter(index: Int, position: Long) = command { controller ->
        val bookId = chapterState.getString(DrivingBridgeCommands.BOOK_ID) ?: return@command
        if (index !in queueTitles.indices) return@command
        controller.sendCustomCommand(DrivingBridgeCommands.seek, Bundle().apply {
            putString(DrivingBridgeCommands.BOOK_ID, bookId)
            putInt(DrivingBridgeCommands.CHAPTER_INDEX, index)
            putLong(DrivingBridgeCommands.POSITION_MS, position.coerceAtLeast(0))
        }).awaitValue()
    }

    private inner class CarControls : MediaSessionCompat.Callback() {
        override fun onPlay() = command { it.play() }
        override fun onPause() = command { it.pause() }
        override fun onStop() = command { it.stop() }
        override fun onRewind() = command { it.seekBack() }
        override fun onFastForward() = command { it.seekForward() }
        override fun onCustomAction(action: String?, extras: Bundle?) {
            val sessionCommand = when (action) {
                SystemMediaControls.rewind.customAction -> SystemMediaControls.rewind
                SystemMediaControls.forward.customAction -> SystemMediaControls.forward
                else -> return
            }
            command { it.sendCustomCommand(sessionCommand, Bundle.EMPTY).awaitValue(); Unit }
        }
        override fun onSkipToPrevious() = command { it.sendCustomCommand(SystemMediaControls.previous, Bundle.EMPTY).awaitValue(); Unit }
        override fun onSkipToNext() = command { it.sendCustomCommand(SystemMediaControls.next, Bundle.EMPTY).awaitValue(); Unit }
        override fun onSeekTo(pos: Long) = seekChapter(chapterState.getInt(DrivingBridgeCommands.CHAPTER_INDEX, -1), pos)
        override fun onSkipToQueueItem(id: Long) { if (id in 0..Int.MAX_VALUE.toLong()) seekChapter(id.toInt(), 0) }
        override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
            if (mediaId == null) return
            command { it.setMediaItem(MediaItem.Builder().setMediaId(mediaId).build()); it.prepare(); it.play() }
        }
        override fun onPlayFromSearch(query: String?, extras: Bundle?) = command {
            it.setMediaItem(MediaItem.Builder().setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery(query.orEmpty()).build()).build())
            it.prepare(); it.play()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        androidx.media3.session.MediaController.releaseFuture(browserFuture)
        carSession.release()
        super.onDestroy()
    }

    companion object {
        private val ACTIONS = PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_STOP or PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID or PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH or
            PlaybackStateCompat.ACTION_SEEK_TO or PlaybackStateCompat.ACTION_SKIP_TO_QUEUE_ITEM or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT
    }
}

private suspend fun <T> ListenableFuture<T>.awaitValue(): T = suspendCancellableCoroutine { continuation ->
    addListener({
        try { continuation.resume(get()) }
        catch (failure: Exception) { continuation.resumeWithException(failure) }
    }, MoreExecutors.directExecutor())
    continuation.invokeOnCancellation { cancel(false) }
}
