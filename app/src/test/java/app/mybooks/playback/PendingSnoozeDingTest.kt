package app.mybooks.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingSnoozeDingTest {
    @Test fun delayedLoadAfterOneSecondStillConfirmsExactlyOnce() {
        val pending = PendingSnoozeDing()
        pending.request(100)
        assertTrue(pending.consume(2_100, enabled = true))
        assertFalse(pending.consume(2_101, enabled = true))
    }

    @Test fun expiredRequestCannotBecomeALateConfirmation() {
        val pending = PendingSnoozeDing()
        pending.request(100)
        assertFalse(pending.consume(5_101, enabled = true))
        assertFalse(pending.consume(5_102, enabled = true))
    }

    @Test fun clearingForCancelStartOrDetachInvalidatesPendingLoad() {
        val pending = PendingSnoozeDing()
        pending.request(100)
        pending.clear()
        assertFalse(pending.consume(200, enabled = true))
    }

    @Test fun newSnoozeReplacesOlderRequestAndConsumesOnlyOnce() {
        val pending = PendingSnoozeDing()
        pending.request(100)
        pending.request(4_000)
        assertTrue(pending.consume(6_000, enabled = true))
        assertFalse(pending.consume(6_001, enabled = true))
    }

    @Test fun disablingSoundBeforeLoadConsumesWithoutPlaying() {
        val pending = PendingSnoozeDing()
        pending.request(100)
        assertFalse(pending.consume(200, enabled = false))
        assertFalse(pending.consume(201, enabled = true))
    }

    @Test fun requestIsAcceptedAtMaximumAgeButNotBeforeItsClock() {
        val pending = PendingSnoozeDing()
        pending.request(100)
        assertTrue(pending.consume(5_100, enabled = true))
        pending.request(6_000)
        assertFalse(pending.consume(5_999, enabled = true))
    }
}
