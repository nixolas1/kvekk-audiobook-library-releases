package app.mybooks.playback

import android.content.Context
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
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

data class CastDevice(val id: String, val name: String, val description: String?)

data class CastUiState(
    /** False on devices without Google Play services; the cast control is then never shown. */
    val supported: Boolean = false,
    val devices: List<CastDevice> = emptyList(),
    val connecting: Boolean = false,
    val connectedTo: String? = null,
) {
    val visible get() = supported && (devices.isNotEmpty() || connecting || connectedTo != null)
}

/** Cast device discovery and connection for the Now Playing control. All calls must run on the main thread. */
data class CastVolume(val level: Int, val maximum: Int)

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
