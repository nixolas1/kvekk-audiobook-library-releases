package app.mybooks.playback

import android.os.BatteryManager
import org.junit.Assert.*
import org.junit.Test
import app.mybooks.data.ListeningSettings

class SleepModeTest {
    @Test fun playbackClockStopsWhenNothingCanAdvance() {
        assertFalse(needsPlaybackClock(false, SleepState()))
        assertFalse(needsPlaybackClock(false, SleepState(sleepMode = true)))
        assertFalse(needsPlaybackClock(false, SleepState(remainingSeconds = 60, target = SleepTarget.ChapterEnd(60_000))))
        assertTrue(needsPlaybackClock(true, SleepState()))
        assertTrue(needsPlaybackClock(false, SleepState(remainingSeconds = 60, target = SleepTarget.Minutes(1))))
        assertTrue(needsPlaybackClock(false, SleepState(expired = true)))
        assertFalse(needsPlaybackClock(false, SleepState(target = SleepTarget.Minutes(1))))
    }

    @Test fun batteryChargingDetectionHonorsExternalPowerAcrossModernChargingStates() {
        // Unplugged stays false for definitive non-charging statuses even if BatteryManager is stale.
        for (status in listOf(
            BatteryManager.BATTERY_STATUS_DISCHARGING,
            BatteryManager.BATTERY_STATUS_NOT_CHARGING,
            BatteryManager.BATTERY_STATUS_FULL,
        )) {
            assertFalse("unplugged status=$status", isChargingFromBattery(0, status, managerCharging = false))
            assertFalse(
                "unplugged status=$status with stale manager",
                isChargingFromBattery(0, status, managerCharging = true, managerStatus = BatteryManager.BATTERY_STATUS_CHARGING),
            )
        }

        // Any external power source counts as charging even when chemical charging is paused/full/weak.
        val plugSources = listOf(
            BatteryManager.BATTERY_PLUGGED_AC,
            BatteryManager.BATTERY_PLUGGED_USB,
            BatteryManager.BATTERY_PLUGGED_WIRELESS,
            BatteryManager.BATTERY_PLUGGED_DOCK,
        )
        val pluggedStatuses = listOf(
            BatteryManager.BATTERY_STATUS_CHARGING,
            BatteryManager.BATTERY_STATUS_NOT_CHARGING, // Pixel 10 80% limit / Adaptive Charging / thermal pause
            BatteryManager.BATTERY_STATUS_FULL,
            BatteryManager.BATTERY_STATUS_DISCHARGING, // Weak USB trickle while plugged in
            BatteryManager.BATTERY_STATUS_UNKNOWN,
        )
        for (source in plugSources) {
            for (status in pluggedStatuses) {
                assertTrue(
                    "plugged=$source status=$status should count as charging even when managerCharging=false",
                    isChargingFromBattery(source, status, managerCharging = false, managerStatus = BatteryManager.BATTERY_STATUS_NOT_CHARGING),
                )
            }
        }

        // Active CHARGING status still counts even if EXTRA_PLUGGED reports 0.
        assertTrue(isChargingFromBattery(0, BatteryManager.BATTERY_STATUS_CHARGING, managerCharging = false))

        // Missing/unknown sticky broadcast falls back to BatteryManager.
        assertFalse(isChargingFromBattery(0, BatteryManager.BATTERY_STATUS_UNKNOWN, managerCharging = false))
        assertFalse(
            isChargingFromBattery(
                0,
                BatteryManager.BATTERY_STATUS_UNKNOWN,
                managerCharging = false,
                managerStatus = BatteryManager.BATTERY_STATUS_DISCHARGING,
            ),
        )
        assertTrue(isChargingFromBattery(0, BatteryManager.BATTERY_STATUS_UNKNOWN, managerCharging = true))
        assertTrue(
            isChargingFromBattery(
                0,
                BatteryManager.BATTERY_STATUS_UNKNOWN,
                managerCharging = false,
                managerStatus = BatteryManager.BATTERY_STATUS_CHARGING,
            ),
        )
    }

    @Test fun reenablingAutoSleepOrChargingGateRearmsWindowWhileUnchangedSettingsHonorCancel() {
        val key = "2026-12-07"
        val enabled = ListeningSettings(autoSleep = true, sleepHour = 22, autoSleepOnlyWhileCharging = true)
        val window = AutomaticSleepWindow(lastAutoSleep = enabled.autoSleep, lastOnlyWhileCharging = enabled.autoSleepOnlyWhileCharging)

        // Explicit cancel suppresses retries when settings have not changed.
        window.consume(key)
        window.observeSettings(enabled, idle = true)
        assertFalse(window.available(key))

        // Toggling autoSleepOnlyWhileCharging off -> on while idle re-arms tonight's window.
        window.observeSettings(enabled.copy(autoSleepOnlyWhileCharging = false), idle = true)
        assertFalse(window.available(key))
        window.observeSettings(enabled.copy(autoSleepOnlyWhileCharging = true), idle = true)
        assertTrue(window.available(key))

        // Toggling autoSleep off -> on while idle also re-arms tonight's window.
        window.consume(key)
        window.observeSettings(enabled.copy(autoSleep = false), idle = true)
        assertFalse(window.available(key))
        window.observeSettings(enabled.copy(autoSleep = true), idle = true)
        assertTrue(window.available(key))

        // Re-enabling while a timer is already active/expired (not idle) does not clear suppression.
        window.consume(key)
        window.observeSettings(enabled.copy(autoSleepOnlyWhileCharging = false), idle = false)
        window.observeSettings(enabled.copy(autoSleepOnlyWhileCharging = true), idle = false)
        assertFalse(window.available(key))
    }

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
