package app.mybooks.playback

import android.media.AudioDeviceInfo
import org.junit.Assert.*
import org.junit.Test

class LocalAudioOutputsTest {
    private val speaker = LocalAudioPort(1, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Device")
    private val safe = LocalAudioPort(2, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE, "Device")
    @Test fun speakerAliasesKeepSelectableNormalPortAndBothRoutingIndicators() {
        val state = logicalAudioOutputs(listOf(safe, speaker), preferred = 2, actual = 2)
        assertEquals(listOf(LocalAudioOutput(1, "Phone speaker")), state.devices)
        assertEquals(1, state.preferred)
        assertEquals(1, state.actual)
    }
    @Test fun distinctSameNamedHeadphonesArePreservedAndSafeOnlySpeakerWorks() {
        val ports = listOf(safe, LocalAudioPort(3, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Buds"),
            LocalAudioPort(4, AudioDeviceInfo.TYPE_USB_HEADSET, "Buds"))
        val state = logicalAudioOutputs(ports, preferred = 3, actual = 4)
        assertEquals(listOf(2, 3, 4), state.devices.map { it.id })
        assertEquals(3, state.preferred)
        assertEquals(4, state.actual)
        assertEquals(2, logicalAudioOutputs(ports, 2, 2).actual)
    }
    @Test fun removedPortsClearIndicators() {
        val state = logicalAudioOutputs(listOf(speaker), 7, 8)
        assertNull(state.preferred)
        assertNull(state.actual)
    }
}
