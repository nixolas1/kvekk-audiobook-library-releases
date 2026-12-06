package app.mybooks.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothOutputChooserTest {
    @Test fun olderAndroidDoesNotInvokeUnsupportedApi() {
        var invoked = false
        assertFalse(dispatchAudioOutputChooser(33) { invoked = true; true })
        assertFalse(invoked)
    }
    @Test fun shownSystemChooserReturnsDispatchSuccess() {
        assertTrue(dispatchAudioOutputChooser(34) { true })
    }
    @Test fun unavailableOrFailingChooserOffersFallback() {
        assertFalse(dispatchAudioOutputChooser(36) { false })
        assertFalse(dispatchAudioOutputChooser(34) { throw IllegalStateException("Unavailable") })
    }
}
