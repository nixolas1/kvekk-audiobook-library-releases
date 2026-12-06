package app.mybooks.playback

import org.junit.Assert.*
import org.junit.Test
import app.mybooks.data.ListeningSettings

class SleepModeTest {
    @Test fun chargingGateAllowsPluggingInDuringTheNightAndPreservesLegacyBehaviorWhenDisabled() {
        val gated = ListeningSettings(autoSleep = true, sleepHour = 22, autoSleepOnlyWhileCharging = true)
        assertFalse(automaticSleepEligible(gated, 21, true))
        assertFalse(automaticSleepEligible(gated, 23, false))
        assertTrue(automaticSleepEligible(gated, 23, true))
        assertTrue(automaticSleepEligible(gated, 2, true))
        assertFalse(automaticSleepEligible(gated, 6, true))
        assertFalse(automaticSleepEligible(gated.copy(autoSleep = false), 23, true))
        assertTrue(automaticSleepEligible(gated.copy(autoSleepOnlyWhileCharging = false), 23, false))
        assertFalse(ListeningSettings().autoSleepOnlyWhileCharging)
    }

    @Test fun latePlugInCanStartAfterBookSwitchAndExplicitCancelSuppressesTheCurrentBook() {
        val settings = ListeningSettings(autoSleep = true, sleepHour = 22, autoSleepOnlyWhileCharging = true)
        val window = AutomaticSleepWindow()
        val key = "2026-12-03"
        fun eligible(charging: Boolean, timerAlreadyRunning: Boolean = false) =
            !timerAlreadyRunning && automaticSleepEligible(settings, 23, charging) && window.available(key)
        assertFalse(eligible(charging = false))
        assertTrue(eligible(charging = true)) // Plugging in did not consume an earlier unplugged attempt.
        assertFalse(eligible(charging = true, timerAlreadyRunning = true))
        window.consume(key)
        assertFalse(eligible(charging = true))
        window.newBook() // Actual book-change cleanup resets the consumed window.
        assertFalse(eligible(charging = false))
        assertTrue(eligible(charging = true))
        window.consume(key) // Explicit user Cancel prevents the next tick from restarting it.
        assertFalse(eligible(charging = true))
        assertTrue(window.available("2026-12-04"))
    }
    @Test fun automaticModeIsTransientAndManualControlTakesOver() {
        val mode = AutomaticSleepMode()
        mode.start(chargingTriggered = true)
        assertTrue(mode.effective(savedMode = false))
        assertTrue(SleepState(remainingSeconds = 60, sleepMode = mode.effective(false)).sleepActive)
        mode.clear() // Timer expires, cancels, or the listener toggles Sleep mode.
        assertFalse(mode.effective(savedMode = false))
        assertTrue(mode.effective(savedMode = true))
        mode.start(chargingTriggered = true)
        mode.start(chargingTriggered = false) // A manual timer replaces the automatic timer.
        assertFalse(mode.effective(savedMode = false))
        assertTrue(mode.effective(savedMode = true))
    }
    @Test fun choiceOnlyTakesEffectWhileTheTimerRuns() {
        assertFalse(SleepState(sleepMode = true).sleepActive)
        assertFalse(SleepState(remainingSeconds = 600).sleepActive)
        assertTrue(SleepState(remainingSeconds = 600, sleepMode = true).sleepActive)
        assertFalse(SleepState(remainingSeconds = null, sleepMode = true, expired = true).sleepActive)
    }
    @Test fun paceFollowsTheActiveState() {
        assertEquals(1.25f to 1.1f, effectivePace(false, 1.25f, 1.1f, .85f, .95f))
        val (speed, pitch) = effectivePace(true, 1.25f, 1.1f, .85f, .95f)
        assertEquals(.85f, speed, 0f)
        assertEquals(.95f * 1.1f, pitch, 1e-6f)
    }
}
