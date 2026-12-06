package app.mybooks.playback

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.session.SessionCommand

internal data class LocalAudioOutput(val id: Int, val name: String)
internal data class LocalAudioOutputState(val devices: List<LocalAudioOutput> = emptyList(), val preferred: Int? = null, val actual: Int? = null)
internal data class LocalAudioPort(val id: Int, val type: Int, val name: String)

/** Speaker safety ports are one destination; all other ports retain their own identity. */
internal fun logicalAudioOutputs(ports: List<LocalAudioPort>, preferred: Int?, actual: Int?): LocalAudioOutputState {
    val speakers = ports.filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE }
    // Prefer the normal selectable port even while Android reports its safe-speaker alias as active.
    val speaker = speakers.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } ?: speakers.firstOrNull()
    val speakerIds = speakers.map { it.id }.toSet()
    fun logicalId(id: Int?): Int? = if (id in speakerIds) speaker?.id else id?.takeIf { target -> ports.any { it.id == target } }
    val devices = ports.mapNotNull { port ->
        when {
            port.id in speakerIds && port.id != speaker?.id -> null
            port.id in speakerIds -> LocalAudioOutput(port.id, "Phone speaker")
            else -> LocalAudioOutput(port.id, port.name.ifBlank { "Audio device" })
        }
    }
    return LocalAudioOutputState(devices, logicalId(preferred), logicalId(actual))
}

internal object LocalAudioOutputCommands {
    const val NAME = "app.mybooks.LOCAL_AUDIO_OUTPUT"
    val command = SessionCommand(NAME, Bundle.EMPTY)
    fun decode(bundle: Bundle) = LocalAudioOutputState(
        (bundle.getIntArray("ids") ?: intArrayOf()).zip(bundle.getStringArray("names").orEmpty()).map { LocalAudioOutput(it.first, it.second) },
        bundle.getInt("preferred", -1).takeIf { it >= 0 }, bundle.getInt("actual", -1).takeIf { it >= 0 })
}

/** Media outputs only. A preference is a request; AudioTrack's observed port confirms routing. */
internal class LocalAudioOutputs(context: Context, private val prefer: (AudioDeviceInfo?) -> Unit, private val changed: (Bundle) -> Unit) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private var preferred: Int? = null
    private var actual: Int? = null
    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()
    }
    init { manager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper())) }
    private fun devices() = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in setOf(
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY,
        AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC) }
    fun select(id: Int): Boolean {
        val device = if (id == -1) null else devices().firstOrNull { it.id == id } ?: return false
        prefer(device)
        preferred = device?.id
        changed(snapshot())
        return true
    }
    fun observed(id: Int?) { if (actual != id) { actual = id; changed(snapshot()) } }
    private fun refresh() {
        val ids = devices().map { it.id }
        if (preferred != null && preferred !in ids) { preferred = null; prefer(null) }
        if (actual !in ids) actual = null
        changed(snapshot())
    }
    fun snapshot(): Bundle {
        val outputs = logicalAudioOutputs(devices().map { LocalAudioPort(it.id, it.type, it.productName.toString()) }, preferred, actual)
        return Bundle().apply {
            putIntArray("ids", outputs.devices.map { it.id }.toIntArray())
            putStringArray("names", outputs.devices.map { it.name }.toTypedArray())
            putInt("preferred", outputs.preferred ?: -1); putInt("actual", outputs.actual ?: -1)
        }
    }
    fun close() { manager.unregisterAudioDeviceCallback(callback) }
}
