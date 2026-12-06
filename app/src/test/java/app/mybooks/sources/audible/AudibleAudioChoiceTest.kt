package app.mybooks.sources.audible

import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.UrlRules
import org.junit.Assert.*
import org.junit.Test

class AudibleAudioChoiceTest {
    @Test fun explicitChoicesRoundTripAndBareLocatorRetainsDefault() {
        for (choice in listOf(null, true, false)) {
            val expected = AudibleAudioChoice("B000000001", choice)
            assertEquals(expected, AudibleAudioChoice.parse(expected.locator))
            assertNull(UrlRules.problem(expected.locator, TransferKind.AAXC))
        }
    }
    @Test fun choicesShareRecordingButNotDownloadInstruction() {
        val enhanced = AudibleAudioChoice("B000000001", true)
        val portable = enhanced.copy(enhanced = false)
        assertNotEquals(enhanced.locator, portable.locator)
        assertTrue(AudibleAudioChoice.sameRecording(enhanced.locator, portable.locator))
        assertTrue(AudibleAudioChoice.sameRecording(enhanced.locator, enhanced.recordingLocator))
        assertFalse(AudibleAudioChoice.sameRecording(enhanced.locator, "audible:B000000002"))
        for (invalid in listOf("audible:B000000001.unknown", "audible:B000000001.enhanced.portable", "audible:../file")) {
            assertNull(AudibleAudioChoice.parse(invalid))
        }
    }
}
