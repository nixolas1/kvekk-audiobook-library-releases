package app.mybooks.playback

import android.content.Context
import android.net.Uri
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.cast.MediaItemConverter
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.CastState
import com.google.android.gms.cast.framework.CastStateListener
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Google Cast to the Default Media Receiver. Our own Media3 session and notification stay in charge,
 * so the Cast framework's notification and media session are disabled. A saved session is not resumed:
 * after a process restart the previous local file server is gone.
 */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions = CastOptions.Builder()
        .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
        .setCastMediaOptions(CastMediaOptions.Builder().setMediaSessionEnabled(false).setNotificationOptions(null).build())
        .setResumeSavedSession(false)
        .setStopReceiverApplicationWhenEndingSession(true)
        .build()
    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

class CastSupport(private val context: Context) {
    private val mutableVolume = MutableStateFlow<CastVolume?>(null)
    val volume = mutableVolume.asStateFlow()
    fun setVolume(level: Int) {
        val route = router.selectedRoute
        if (state.value.connectedTo != null && route.volumeHandling == MediaRouter.RouteInfo.PLAYBACK_VOLUME_VARIABLE) {
            route.requestSetVolume(level.coerceIn(0, route.volumeMax))
        }
    }
    val castContext: CastContext? by lazy {
        runCatching {
            if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) != ConnectionResult.SUCCESS) null
            else CastContext.getSharedInstance(context)
        }.getOrNull()
    }
    private val router by lazy { MediaRouter.getInstance(context) }
    private val selector by lazy {
        MediaRouteSelector.Builder()
            .addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID))
            .build()
    }
    private val mutable = MutableStateFlow(CastUiState())
    val state: StateFlow<CastUiState> = mutable.asStateFlow()
    private var watchers = 0
    private var scanners = 0
    private var registeredFlags = 0
    private val castStateListener = CastStateListener { refresh() }
    private val routes = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
        override fun onRouteVolumeChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
        override fun onRouteSelected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) = refresh()
        override fun onRouteUnselected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) = refresh()
    }

    /**
     * Discovery runs while a screen showing the cast control is visible; [active] scans harder while the
     * device list is open. Returns the matching stop action.
     */
    fun startDiscovery(active: Boolean = false): () -> Unit {
        val cast = castContext ?: return {}
        watchers++
        if (active) scanners++
        applyDiscovery(cast)
        var stopped = false
        return {
            if (!stopped) {
                stopped = true
                watchers--
                if (active) scanners--
                applyDiscovery(cast)
            }
        }
    }

    private fun applyDiscovery(cast: CastContext) {
        val flags = when {
            watchers == 0 -> 0
            scanners > 0 -> MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN
            else -> MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY
        }
        if (flags == registeredFlags) return
        // MediaRouter only ever adds flags to a registered callback, so re-register to scan less.
        if (registeredFlags != 0) router.removeCallback(routes) else cast.addCastStateListener(castStateListener)
        if (flags != 0) router.addCallback(selector, routes, flags) else cast.removeCastStateListener(castStateListener)
        registeredFlags = flags
        refresh()
    }

    /** Selecting the route lets the Cast framework start its session; AudioService then moves playback over. */
    fun connect(id: String) {
        router.routes.firstOrNull { it.id == id }?.let(router::selectRoute)
    }

    fun disconnect() {
        castContext?.sessionManager?.endCurrentSession(true)
    }

    internal fun createPlaybackBridge(context: Context): CastPlaybackBridge =
        GmsCastPlaybackBridge(context.applicationContext, this)

    private fun refresh() {
        val cast = castContext ?: run { mutable.value = CastUiState(); return }
        val castState = cast.castState
        val devices = router.routes.filter { !it.isDefault && !it.isBluetooth && it.isEnabled && it.matchesSelector(selector) }
            .map { CastDevice(it.id, it.name, it.description) }
        val selected = router.selectedRoute
        mutableVolume.value = if (castState == CastState.CONNECTED && selected.volumeMax > 0 &&
            selected.volumeHandling == MediaRouter.RouteInfo.PLAYBACK_VOLUME_VARIABLE) CastVolume(selected.volume, selected.volumeMax) else null
        mutable.value = CastUiState(supported = true, devices = devices, connecting = castState == CastState.CONNECTING,
            connectedTo = if (castState == CastState.CONNECTED) cast.sessionManager.currentCastSession?.castDevice?.friendlyName ?: "Cast device" else null)
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class GmsCastPlaybackBridge(
    private val appContext: Context,
    private val castSupport: CastSupport,
) : CastPlaybackBridge {
    private var castPlayer: CastPlayer? = null
    private var castServer: CastMediaServer? = null
    /** Last position the receiver reported; a session that drops can leave the cast player without one. */
    private var castPosition: Pair<Int, Long>? = null
    /** Receiver queue loads autoplay; the start item of a paused load must not. Set only around a load. */
    private var castPausedStartId: String? = null
    /** LAN URL sent to the receiver → the library item it stands for. */
    private val castOriginals = HashMap<String, MediaItem>()

    /**
     * Only the receiver sees LAN URLs. The cast player rebuilds its playlist from the receiver's queue, so
     * items coming back are mapped to the originals; chapters, history and progress keep matching the library.
     */
    private val castConverter = object : MediaItemConverter {
        private val default = DefaultMediaItemConverter()
        override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem = default.toMediaQueueItem(castItem(mediaItem)).let {
            if (mediaItem.mediaId == castPausedStartId) MediaQueueItem.Builder(it).setAutoplay(false).build() else it
        }
        override fun toMediaItem(mediaQueueItem: MediaQueueItem): MediaItem = default.toMediaItem(mediaQueueItem).let {
            castOriginals[it.localConfiguration?.uri?.toString()] ?: it
        }
    }

    override val remotePlayer: Player?
        get() = castPlayer

    override fun start(onAvailable: (Player) -> Unit, onUnavailable: () -> Unit) {
        val cast = castSupport.castContext ?: return
        castPlayer = CastPlayer(cast, castConverter).also { remote ->
            remote.setSessionAvailabilityListener(object : SessionAvailabilityListener {
                override fun onCastSessionAvailable() = onAvailable(remote)
                override fun onCastSessionUnavailable() = onUnavailable()
            })
            if (remote.isCastSessionAvailable) onAvailable(remote)
        }
    }

    override fun load(items: List<MediaItem>, startIndex: Int, startPositionMs: Long, playWhenReady: Boolean): Boolean {
        val remote = castPlayer ?: return false
        castPosition = null
        castPausedStartId = if (playWhenReady) null else items.getOrNull(startIndex)?.mediaId
        try {
            remote.setMediaItems(items, startIndex, startPositionMs)
        } finally {
            castPausedStartId = null
        }
        remote.playWhenReady = playWhenReady
        remote.prepare()
        return true
    }

    override fun rememberPosition() {
        val remote = castPlayer ?: return
        if (remote.currentMediaItem != null && remote.playbackState != Player.STATE_IDLE) {
            castPosition = remote.currentMediaItemIndex to remote.currentPosition.coerceAtLeast(0)
        }
    }

    override fun consumePosition(): Pair<Int, Long>? = castPosition.also { castPosition = null }

    override fun clearPosition() {
        castPosition = null
    }

    override fun onReturnedToLocal() {
        castServer?.stop()
        castServer = null
        castOriginals.clear()
        castPosition = null
    }

    override fun release() {
        castPlayer?.setSessionAvailabilityListener(null)
        castPlayer?.release()
        castPlayer = null
        castServer?.stop()
        castServer = null
        castOriginals.clear()
        castPosition = null
    }

    /** A receiver-playable copy: local files are served over the LAN and every item carries its MIME type. */
    private fun castItem(item: MediaItem): MediaItem {
        check(ProtectedOfflinePlayback.canCast(item)) { ProtectedOfflinePlayback.CAST_ERROR }
        val uri = item.localConfiguration?.uri ?: return item
        val server = castServer ?: CastMediaServer(appContext).also { castServer = it }
        val mime = item.localConfiguration?.mimeType ?: castMimeType(uri.lastPathSegment) { appContext.contentResolver.getType(uri) }
        val served = if (uri.isLocalFile()) server.urlFor(uri, mime) ?: uri else uri
        val artwork = item.mediaMetadata.artworkUri?.let { art ->
            if (art.isLocalFile()) server.urlFor(art, appContext.contentResolver.getType(art) ?: "image/jpeg") else art
        }
        castOriginals[served.toString()] = item
        return item.buildUpon().setUri(served).setMimeType(mime)
            .setMediaMetadata(item.mediaMetadata.buildUpon().setArtworkUri(artwork).build()).build()
    }

    private fun Uri.isLocalFile() = scheme == "file" || scheme == "content"
}
