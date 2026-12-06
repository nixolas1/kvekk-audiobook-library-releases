package app.mybooks.playback

import android.media.AudioDeviceInfo
import java.security.MessageDigest
import java.util.Locale

/** Local profile identity; a shared route cannot distinguish individual accessories. */
data class EqualizerOutput(val key: String, val name: String, val shared: Boolean = false)

/** Never persist AudioDeviceInfo.id: Android reassigns port IDs on reconnect/reboot. */
internal fun equalizerOutput(type: Int, address: String, name: String): EqualizerOutput {
    val label = name.trim().take(100)
    return when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE ->
            EqualizerOutput("builtin:speaker", "Built-in speaker")
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> EqualizerOutput("builtin:earpiece", "Earpiece")
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST,
        AudioDeviceInfo.TYPE_HEARING_AID -> {
            val stable = address.trim().lowercase(Locale.ROOT).takeUnless {
                !it.matches(Regex("(?:[0-9a-f]{2}:){5}[0-9a-f]{2}")) ||
                    it in setOf("02:00:00:00:00:00", "00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff")
            }
            if (stable != null) EqualizerOutput("bluetooth:${profileHash(stable)}", label.ifBlank { "Bluetooth audio" })
            else EqualizerOutput("shared:bluetooth", label.ifBlank { "Bluetooth audio" }, shared = true)
        }
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET ->
            EqualizerOutput("shared:wired", "Wired headphones", shared = true)
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY ->
            // USB audio addresses often encode ephemeral ALSA card numbers, not accessory serials.
            EqualizerOutput("shared:usb:${profileHash(label)}", label.ifBlank { "USB audio" }, shared = true)
        AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC ->
            EqualizerOutput("shared:hdmi", label.ifBlank { "HDMI audio" }, shared = true)
        else -> EqualizerOutput("shared:type:$type", label.ifBlank { "Audio output" }, shared = true)
    }
}

private fun profileHash(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
