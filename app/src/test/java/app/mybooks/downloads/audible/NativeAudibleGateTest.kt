package app.mybooks.downloads.audible

import org.junit.Assert.*
import org.junit.Test

class NativeAudibleGateTest {
    @Test fun disabledNewDownloadsUseTheExistingPortablePath() {
        assertFalse(NativeAudioPolicy.shouldTryNative(enabled = false, committed = false, pending = false))
    }

    @Test fun optingOutPreservesCompletedAndPausedNativeDownloads() {
        assertTrue(NativeAudioPolicy.shouldTryNative(enabled = false, committed = true, pending = false))
        assertTrue(NativeAudioPolicy.shouldTryNative(enabled = false, committed = false, pending = true))
        assertTrue(NativeAudioPolicy.shouldTryNative(enabled = false, committed = true, pending = true))
    }

    @Test fun explicitOptInAllowsNewNativeAcquisition() {
        assertTrue(NativeAudioPolicy.shouldTryNative(enabled = true, committed = false, pending = false))
    }
}
