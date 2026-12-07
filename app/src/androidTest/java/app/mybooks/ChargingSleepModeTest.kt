package app.mybooks

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.playback.SleepController
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.TimeZone

/** Device battery simulation is permitted only on the disposable QA emulator. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ChargingSleepModeTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }
    private fun shell(command: String) {
        instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
        }
    }
    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (!condition()) {
            if (SystemClock.elapsedRealtime() >= deadline) fail(message)
            SystemClock.sleep(50)
        }
    }
    private fun stickyBattery(context: Context): Pair<Int, Int> {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return 0 to BatteryManager.BATTERY_STATUS_UNKNOWN
        return intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) to
            intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
    }
    private fun setBattery(context: Context, source: String?, expectedPlugged: Int, status: Int, level: Int? = null, controller: SleepController? = null) {
        shell("cmd battery unplug")
        if (level != null) shell("cmd battery set level $level")
        if (source != null) shell("cmd battery set $source 1")
        shell("cmd battery set status $status")
        await("Battery sticky broadcast did not reach plugged=$expectedPlugged status=$status") {
            stickyBattery(context) == (expectedPlugged to status) &&
                (controller == null || onMain { controller.onExternalPower } ==
                    (expectedPlugged > 0 || status == BatteryManager.BATTERY_STATUS_CHARGING))
        }
    }
    private fun withSleepHarness(
        startPlaying: Boolean = true,
        block: (app: AudiobookApp, player: ExoPlayer, controller: SleepController, battery: BatteryManager) -> Unit,
    ) {
        val app = instrumentation.targetContext.applicationContext as AudiobookApp
        assumeTrue("Never simulate battery state on the real app", app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.coverqa"))
        assumeTrue("Battery simulation requires a disposable emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val originalSettings = app.preferences.state.value
        val originalTimezone = TimeZone.getDefault()
        val audio = File(app.cacheDir, "charging-sleep-fixture.wav")
        var player: ExoPlayer? = null
        var controller: SleepController? = null
        try {
            // Change this process's wall-clock zone only. The device/user timezone is untouched.
            val utcHour = LocalDateTime.now(ZoneOffset.UTC).hour
            val offset = ((23 - utcHour + 12) % 24) - 12
            TimeZone.setDefault(TimeZone.getTimeZone(ZoneOffset.ofHours(offset)))
            assertTrue(LocalDateTime.now().hour >= 22 || LocalDateTime.now().hour < 6)
            app.preferences.update(originalSettings.copy(autoSleep = true, autoSleepOnlyWhileCharging = true,
                sleepHour = 22, sleepMinutes = 30, sleepMode = false, shakeSnooze = false,
                playbackSpeed = 1.2f, sleepSpeed = .8f))
            instrumentation.context.assets.open("playback-check.wav").use { input -> audio.outputStream().use(input::copyTo) }
            setBattery(app, controller = controller, source = null, expectedPlugged = 0, status = BatteryManager.BATTERY_STATUS_DISCHARGING)
            val battery = app.getSystemService(BatteryManager::class.java)
            onMain {
                player = ExoPlayer.Builder(app).build().apply {
                    repeatMode = Player.REPEAT_MODE_ONE
                    setMediaItem(MediaItem.fromUri(audio.toURI().toString()))
                    prepare()
                    if (startPlaying) play()
                }
                controller = SleepController(app, app.preferences).also {
                    it.attach(player!!)
                    it.updateContext("charging-sleep-first", 0, emptyList())
                }
            }
            if (startPlaying) {
                await("Real Media3 fixture did not play and advance") {
                    onMain { player!!.isPlaying && player!!.currentPosition >= 250 }
                }
            } else {
                await("Real Media3 fixture did not prepare while paused") {
                    onMain { player!!.playbackState == Player.STATE_READY && !player!!.isPlaying }
                }
            }
            block(app, player!!, controller!!, battery)
        } finally {
            try {
                onMain { controller?.detach(); player?.release() }
            } finally {
                try { shell("cmd battery reset") } finally {
                    TimeZone.setDefault(originalTimezone)
                    app.preferences.update(originalSettings)
                    audio.delete()
                }
            }
        }
    }

    @Test fun latePlugInActivatesTransientSleepModeAndBookSwitchDoesNotSuppressIt() = withSleepHarness { app, player, controller, _ ->
        val originalSleepPitch = app.preferences.state.value.sleepPitch
        // Ordering 1: play while unplugged -> connect charger after sleepHour -> activates Sleep mode + timer.
        onMain { controller.tick() }
        assertNull(controller.state.value.remainingSeconds)
        assertFalse(controller.state.value.sleepActive)

        setBattery(app, controller = controller, source = "ac", expectedPlugged = BatteryManager.BATTERY_PLUGGED_AC, status = BatteryManager.BATTERY_STATUS_CHARGING)
        await("Plugging in while playing did not activate automatic Sleep mode") {
            onMain { controller.state.value.sleepActive }
        }
        assertNotNull(controller.state.value.remainingSeconds)
        assertFalse("Automatic session must preserve saved mode", app.preferences.state.value.sleepMode)
        onMain {
            assertEquals(.8f, player.playbackParameters.speed, .001f)
            controller.cancel()
            assertFalse(controller.state.value.sleepActive)
            assertEquals(1.2f, player.playbackParameters.speed, .001f)
        }

        // Charging cannot replace a manual timer or enable its mode behind the listener's back.
        setBattery(app, controller = controller, source = null, expectedPlugged = 0, status = BatteryManager.BATTERY_STATUS_DISCHARGING)
        onMain {
            controller.updateContext("charging-sleep-manual", 0, emptyList())
            controller.start(12)
        }
        setBattery(app, controller = controller, source = "ac", expectedPlugged = BatteryManager.BATTERY_PLUGGED_AC, status = BatteryManager.BATTERY_STATUS_CHARGING)
        onMain {
            controller.tick()
            assertFalse(controller.state.value.sleepActive)
            assertTrue(controller.state.value.remainingSeconds!! in 700L..720L)
            // Real book-switch cleanup cancels the old timer without consuming the new window.
            controller.updateContext("charging-sleep-second", 0, emptyList())
            assertNull(controller.state.value.remainingSeconds)
            controller.tick()
            assertTrue(controller.state.value.sleepActive)
            assertEquals(.8f, player.playbackParameters.speed, .001f)
            controller.cancel()
            assertFalse(controller.state.value.sleepActive)
            assertEquals(1.2f, player.playbackParameters.speed, .001f)
        }
        assertFalse(app.preferences.state.value.sleepMode)
        assertEquals(originalSleepPitch, app.preferences.state.value.sleepPitch, 0f)
    }

    @Test fun plugInBeforePlayActivatesTransientSleepModeOncePlaybackStarts() = withSleepHarness(startPlaying = false) { app, player, controller, _ ->
        // Ordering 2: connect charger first while paused -> then start playback after sleepHour.
        setBattery(app, controller = controller, source = "ac", expectedPlugged = BatteryManager.BATTERY_PLUGGED_AC, status = BatteryManager.BATTERY_STATUS_CHARGING)
        onMain { controller.tick() }
        assertNull("Paused playback must not start the sleep timer early", controller.state.value.remainingSeconds)
        assertFalse(controller.state.value.sleepActive)

        onMain { player.play() }
        await("Real Media3 fixture did not start playing after plug-in") {
            onMain { player.isPlaying && player.currentPosition >= 250 }
        }
        await("Starting playback while already plugged in did not activate automatic Sleep mode") {
            onMain { controller.tick(); controller.state.value.sleepActive }
        }
        assertNotNull(controller.state.value.remainingSeconds)
        assertFalse("Automatic session must preserve saved mode", app.preferences.state.value.sleepMode)
        onMain {
            assertEquals(.8f, player.playbackParameters.speed, .001f)
            controller.cancel()
            assertFalse(controller.state.value.sleepActive)
            assertEquals(1.2f, player.playbackParameters.speed, .001f)
        }
    }

    @Test fun wirelessNotChargingAndAcFullStillActivateAutomaticSleepMode() = withSleepHarness { app, player, controller, battery ->
        // Pixel 10 Charging Optimization (Limit to 80% / Adaptive Charging) on Qi2/wireless charger:
        // Level 80 (< AOSP battery_charging_enforce_level=90) + EXTRA_PLUGGED == BATTERY_PLUGGED_WIRELESS
        // + EXTRA_STATUS == BATTERY_STATUS_NOT_CHARGING causes BatteryManager.isCharging == false.
        setBattery(
            app,
            controller = controller,
            source = "wireless",
            expectedPlugged = BatteryManager.BATTERY_PLUGGED_WIRELESS,
            status = BatteryManager.BATTERY_STATUS_NOT_CHARGING,
            level = 80,
        )
        assertEquals(BatteryManager.BATTERY_PLUGGED_WIRELESS, stickyBattery(app).first)
        await("Expected BatteryManager.isCharging == false under NOT_CHARGING at 80%") { !battery.isCharging }
        assertFalse("Reproduces Pixel 10 bug: BatteryManager.isCharging is false", battery.isCharging)

        await("Wireless plugged + NOT_CHARGING must activate Sleep mode from its battery event") {
            onMain { controller.state.value.sleepActive }
        }
        assertNotNull(controller.state.value.remainingSeconds)
        onMain {
            assertEquals(.8f, player.playbackParameters.speed, .001f)
            controller.cancel()
            assertFalse(controller.state.value.sleepActive)
            controller.updateContext("charging-sleep-ac-full", 0, emptyList())
        }

        // AC plugged while battery is 100% FULL must also activate automatic Sleep mode.
        setBattery(
            app,
            controller = controller,
            source = "ac",
            expectedPlugged = BatteryManager.BATTERY_PLUGGED_AC,
            status = BatteryManager.BATTERY_STATUS_FULL,
            level = 100,
        )
        await("AC plugged + FULL must activate Sleep mode from its battery event") {
            onMain { controller.state.value.sleepActive }
        }
        assertNotNull(controller.state.value.remainingSeconds)
        onMain { assertEquals(.8f, player.playbackParameters.speed, .001f) }
        assertFalse(app.preferences.state.value.sleepMode)
    }

    @Test fun detachDuringSleepWindowDoesNotSuppressAutomaticSleepAfterReattach() = withSleepHarness { app, player, controller, _ ->
        // Detaching while unplugged during the sleep window (e.g. AudioService.onDestroy) must not consume the window.
        onMain {
            controller.tick()
            assertFalse(controller.state.value.sleepActive)
            controller.detach()
            controller.attach(player)
        }
        setBattery(app, controller = controller, source = "ac", expectedPlugged = BatteryManager.BATTERY_PLUGGED_AC, status = BatteryManager.BATTERY_STATUS_CHARGING)
        await("Reattaching and plugging in must activate Sleep mode from its battery event") {
            onMain { controller.state.value.sleepActive }
        }
        assertNotNull(controller.state.value.remainingSeconds)
        onMain { assertEquals(.8f, player.playbackParameters.speed, .001f) }
    }
}
