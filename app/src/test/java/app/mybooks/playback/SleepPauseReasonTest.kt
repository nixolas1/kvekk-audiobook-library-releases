package app.mybooks.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepPauseReasonTest {
    @Test fun timerPauseRemainsAttributedUntilTheQueuedCallbackAndOnlyOnce() {
        val reason = SleepPauseReason()
        reason.expiring(playWhenReady = true)
        assertTrue(reason.consume(playWhenReady = false))
        assertFalse(reason.consume(playWhenReady = false))
    }

    @Test fun expiryWhileAlreadyPausedDoesNotAttributeALaterManualPauseToTheTimer() {
        val reason = SleepPauseReason()
        reason.expiring(playWhenReady = false)
        assertFalse(reason.consume(playWhenReady = false))
    }

    @Test fun playbackRestartClearsAnyUnconsumedStopReason() {
        val reason = SleepPauseReason()
        reason.expiring(playWhenReady = true)
        assertFalse(reason.consume(playWhenReady = true))
        assertFalse(reason.consume(playWhenReady = false))
    }

    @Test fun detachClearsTheOldPlayerReason() {
        val reason = SleepPauseReason()
        reason.expiring(playWhenReady = true)
        reason.clear()
        assertFalse(reason.consume(playWhenReady = false))
    }
}
