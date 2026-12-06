package app.mybooks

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
    private fun charging(enabled: Boolean) {
        shell("cmd battery unplug")
        if (enabled) {
            shell("cmd battery set ac 1")
            shell("cmd battery set status 2")
        } else shell("cmd battery set status 3")
    }

    @Test fun latePlugInActivatesTransientSleepModeAndBookSwitchDoesNotSuppressIt() {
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
            charging(false)
            val battery = app.getSystemService(BatteryManager::class.java)
            await("Battery simulator did not unplug") { !battery.isCharging }
            onMain {
                player = ExoPlayer.Builder(app).build().apply {
                    repeatMode = Player.REPEAT_MODE_ONE
                    setMediaItem(MediaItem.fromUri(audio.toURI().toString()))
                    prepare()
                    play()
                }
                controller = SleepController(app, app.preferences).also {
                    it.attach(player!!)
                    it.updateContext("charging-sleep-first", 0, emptyList())
                }
            }
            await("Real Media3 fixture did not play and advance") {
                onMain { player!!.isPlaying && player!!.currentPosition >= 250 }
            }
            onMain { controller!!.tick() }
            assertNull(controller!!.state.value.remainingSeconds)
            assertFalse(controller!!.state.value.sleepActive)

            charging(true)
            await("Plugging in did not activate automatic Sleep mode") {
                onMain { controller!!.tick(); controller!!.state.value.sleepActive }
            }
            assertFalse("Automatic session must preserve saved mode", app.preferences.state.value.sleepMode)
            onMain {
                assertEquals(.8f, player!!.playbackParameters.speed, .001f)
                controller!!.cancel()
                assertFalse(controller!!.state.value.sleepActive)
                assertEquals(1.2f, player!!.playbackParameters.speed, .001f)
            }

            // Charging cannot replace a manual timer or enable its mode behind the listener's back.
            charging(false)
            await("Battery simulator did not unplug again") { !battery.isCharging }
            onMain {
                controller!!.updateContext("charging-sleep-manual", 0, emptyList())
                controller!!.start(12)
            }
            charging(true)
            await("Battery simulator did not charge again") { battery.isCharging }
            onMain {
                controller!!.tick()
                assertFalse(controller!!.state.value.sleepActive)
                assertTrue(controller!!.state.value.remainingSeconds!! in 700L..720L)
                // Real book-switch cleanup cancels the old timer without consuming the new window.
                controller!!.updateContext("charging-sleep-second", 0, emptyList())
                assertNull(controller!!.state.value.remainingSeconds)
                controller!!.tick()
                assertTrue(controller!!.state.value.sleepActive)
                assertEquals(.8f, player!!.playbackParameters.speed, .001f)
                controller!!.cancel()
                assertFalse(controller!!.state.value.sleepActive)
                assertEquals(1.2f, player!!.playbackParameters.speed, .001f)
            }
            assertFalse(app.preferences.state.value.sleepMode)
            assertEquals(originalSettings.sleepPitch, app.preferences.state.value.sleepPitch, 0f)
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
}
