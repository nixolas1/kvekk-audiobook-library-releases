package app.mybooks.playback

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Observes the route actually used by Media3's AudioTrack. A connected device is never assumed to
 * be the output. This monitor borrows tracks; Media3 remains responsible for releasing them.
 */
class AudioOutputMonitor(context: Context, private val onOutput: (EqualizerOutput?) -> Unit, private val onPort: (Int?) -> Unit = {}) {
    private val main = Handler(Looper.getMainLooper())
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val closed = AtomicBoolean(false)
    // Announced on the playback thread, before a replacement is adopted on main. Old callbacks
    // therefore cannot publish during the gap between creating and adopting a new track.
    private val generation = AtomicLong(0)

    // Everything below is accessed only on the main thread.
    private var track: AudioTrack? = null
    private var activeGeneration = 0L
    private var routingListener: AudioRouting.OnRoutingChangedListener? = null
    private var initialPoll: Runnable? = null
    private var registered = false
    private var routedPort: Int? = null
    private var lastRoutedDevice: AudioDeviceInfo? = null
    private var lastEmitted: EqualizerOutput? = null
    private var hasEmitted = false
    private val removedPorts = mutableSetOf<Int>()

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (closed.get()) return
            addedDevices.forEach { removedPorts.remove(it.id) }
            refreshCurrentTrack()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (closed.get()) return
            removedDevices.forEach { removedPorts.add(it.id) }
            if (activeGeneration != generation.get()) return
            if (routedPort in removedPorts) {
                routedPort = null
                lastRoutedDevice = null
                emit(null)
            }
            // Re-query the current track; never substitute another item from the device list.
            refreshCurrentTrack()
        }
    }

    init {
        main.post {
            if (!closed.get()) audioManager?.let { manager ->
                registered = runCatching { manager.registerAudioDeviceCallback(devices, main) }.isSuccess
            }
        }
    }

    /** May be called on Media3's playback thread. The track may not be playing/routed yet. */
    fun trackCreated(newTrack: AudioTrack) {
        if (closed.get()) return
        val token = generation.incrementAndGet()
        main.post {
            if (closed.get() || generation.get() != token) return@post
            detachTrack()
            track = newTrack
            activeGeneration = token
            routedPort = null
            lastRoutedDevice = null
            emit(null)
            val listener = AudioRouting.OnRoutingChangedListener { router ->
                if (router === newTrack && owns(newTrack, token)) refresh(newTrack, token)
            }
            routingListener = listener
            runCatching { newTrack.addOnRoutingChangedListener(listener, main) }
            refresh(newTrack, token)
        }
    }

    /**
     * Re-read the actual route after a permission result or resume. Android may retain a redacted
     * AudioDeviceInfo in its port cache until a routing/device change; this is not a cache flush.
     */
    fun refresh() {
        if (closed.get()) return
        main.post { if (!closed.get()) refreshCurrentTrack() }
    }

    /** Invalidates callbacks immediately, then removes Android listeners on their owning thread. */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        generation.incrementAndGet()
        main.post {
            detachTrack()
            if (registered) runCatching { audioManager?.unregisterAudioDeviceCallback(devices) }
            registered = false
            routedPort = null
            lastRoutedDevice = null
            emit(null)
        }
    }

    private fun refreshCurrentTrack() {
        val current = track ?: return
        if (owns(current, activeGeneration)) refresh(current, activeGeneration)
    }

    private fun refresh(current: AudioTrack, token: Long) {
        if (!owns(current, token)) return
        if (readRoute(current, token)) cancelPoll() else startInitialPoll(current, token)
    }

    private fun owns(current: AudioTrack, token: Long): Boolean =
        !closed.get() && generation.get() == token && activeGeneration == token && track === current

    /** Returns true once a real route is known, including a still-connected paused route. */
    private fun readRoute(current: AudioTrack, token: Long): Boolean {
        if (!owns(current, token)) return false
        val device = runCatching { current.routedDevice }.getOrNull()?.takeUnless { it.id in removedPorts }
        if (device != null) {
            val output = describeOutput(device)
            routedPort = device.id
            lastRoutedDevice = device
            emit(output)
            return true
        }
        // Android documents null routedDevice for paused tracks. Retain only a previously observed
        // route whose exact port is still present, never a guessed Bluetooth/wired priority.
        val paused = runCatching {
            current.state == AudioTrack.STATE_INITIALIZED && current.playState != AudioTrack.PLAYSTATE_PLAYING
        }.getOrDefault(false)
        val connectedDevice = routedPort?.takeUnless { it in removedPorts }?.let { id ->
            runCatching {
                audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.firstOrNull { it.id == id }
            }.getOrNull()
        }
        if (paused && connectedDevice != null && lastRoutedDevice != null) {
            // Only refresh metadata for the exact previously routed port. Re-evaluate permission
            // even when Android returns null for a paused track; never select a different device.
            val output = describeOutput(connectedDevice)
            lastRoutedDevice = connectedDevice
            emit(output)
            return true
        }
        routedPort = null
        lastRoutedDevice = null
        emit(null)
        return false
    }

    private fun describeOutput(device: AudioDeviceInfo): EqualizerOutput {
        // Do not trust an unredacted cached Bluetooth identity after permission is revoked,
        // including platform branches that do not anonymize the underlying AudioDeviceInfo.
        val addressAllowed = Build.VERSION.SDK_INT < 31 ||
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        val address = if (Build.VERSION.SDK_INT >= 28 && addressAllowed) runCatching { device.address }.getOrDefault("") else ""
        return equalizerOutput(device.type, address, device.productName.toString())
    }

    /** Covers initial native route setup without running a permanent playback-position poll. */
    private fun startInitialPoll(current: AudioTrack, token: Long) {
        cancelPoll()
        var attemptsLeft = INITIAL_ROUTE_ATTEMPTS
        val poll = object : Runnable {
            override fun run() {
                if (!owns(current, token)) return
                if (readRoute(current, token) || --attemptsLeft <= 0) {
                    initialPoll = null
                } else main.postDelayed(this, INITIAL_ROUTE_INTERVAL_MS)
            }
        }
        initialPoll = poll
        main.postDelayed(poll, INITIAL_ROUTE_INTERVAL_MS)
    }

    private fun cancelPoll() {
        initialPoll?.let(main::removeCallbacks)
        initialPoll = null
    }

    private fun detachTrack() {
        cancelPoll()
        val oldTrack = track
        val oldListener = routingListener
        if (oldTrack != null && oldListener != null) runCatching { oldTrack.removeOnRoutingChangedListener(oldListener) }
        track = null
        routingListener = null
    }

    private fun emit(value: EqualizerOutput?) {
        onPort(routedPort)
        if (!hasEmitted || lastEmitted != value) {
            lastEmitted = value
            hasEmitted = true
            onOutput(value)
        }
    }

    private companion object {
        const val INITIAL_ROUTE_INTERVAL_MS = 125L
        const val INITIAL_ROUTE_ATTEMPTS = 40
    }
}
