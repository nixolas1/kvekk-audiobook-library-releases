package app.mybooks.playback

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EqualizerOutputTest {
    private val a2dp = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP

    @Test fun bluetoothKeyHashesAddressAndIgnoresCaseAndRenames() {
        val first = equalizerOutput(a2dp, "AA:BB:CC:DD:EE:FF", "Buds")
        val renamed = equalizerOutput(a2dp, " aa:bb:cc:dd:ee:ff ", "My Buds")
        assertEquals(first.key, renamed.key)
        assertEquals("My Buds", renamed.name)
        assertFalse(first.shared)
        assertTrue(first.key.startsWith("bluetooth:"))
        assertFalse("raw address must not be stored", first.key.contains("aa:bb", ignoreCase = true))
    }

    @Test fun twoBluetoothAddressesWithSameNameAreDistinct() {
        assertNotEquals(
            equalizerOutput(a2dp, "AA:BB:CC:DD:EE:01", "Headset").key,
            equalizerOutput(a2dp, "AA:BB:CC:DD:EE:02", "Headset").key,
        )
    }

    @Test fun missingOrPlaceholderBluetoothAddressUsesSharedFallback() {
        for (addr in listOf("", "  ", "02:00:00:00:00:00", "00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff", "redacted", "XX:XX:XX:XX:EE:FF", "0")) {
            val o = equalizerOutput(a2dp, addr, "Buds")
            assertEquals("shared:bluetooth", o.key); assertTrue(o.shared)
        }
        assertEquals("Bluetooth audio", equalizerOutput(a2dp, "", "  ").name)
    }

    @Test fun wiredHeadphonesAndHeadsetShareOneProfile() {
        val phones = equalizerOutput(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, "", "x")
        val headset = equalizerOutput(AudioDeviceInfo.TYPE_WIRED_HEADSET, "", "y")
        assertEquals(phones.key, headset.key); assertTrue(phones.shared)
    }

    @Test fun builtinSpeakerIsNotSharedAndSafeVariantMatches() {
        val speaker = equalizerOutput(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "", "")
        assertEquals(speaker.key, equalizerOutput(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE, "", "").key)
        assertFalse(speaker.shared)
    }

    @Test fun usbIgnoresEphemeralAddressButSeparatesByName() {
        val one = equalizerOutput(AudioDeviceInfo.TYPE_USB_HEADSET, "card=1;device=0", "DAC")
        assertEquals(one.key, equalizerOutput(AudioDeviceInfo.TYPE_USB_HEADSET, "card=3;device=0", "DAC").key)
        assertNotEquals(one.key, equalizerOutput(AudioDeviceInfo.TYPE_USB_HEADSET, "card=1;device=0", "Other").key)
    }
}
