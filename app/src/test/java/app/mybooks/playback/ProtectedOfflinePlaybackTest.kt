package app.mybooks.playback

import org.junit.Assert.*
import org.junit.Test

class ProtectedOfflinePlaybackTest {
    @Test fun privateNativeAndDrmCannotBeSentToCast() {
        assertFalse(canCastAudioUri("audible-offline://opaque"))
        assertFalse(canCastAudioUri("AUDIBLE-OFFLINE://opaque"))
        assertFalse(canCastAudioUri("file:///private/ciphertext", hasDrm = true))
    }
    @Test fun ordinaryLocalAndRemoteAudioRemainCastEligible() {
        assertTrue(canCastAudioUri("content://books/one"))
        assertTrue(canCastAudioUri("https://example.com/audio.mp3"))
    }
}
