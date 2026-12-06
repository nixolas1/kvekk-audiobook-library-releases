package app.mybooks.playback

import android.os.SystemClock
import android.net.Uri
import androidx.media3.common.MediaItem
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.Preferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the real loaded media cue; output is captured separately from the emulator. */
@RunWith(AndroidJUnit4::class)
class SleepSnoozeSoundTest {
    /** External runner must send emulator sensor samples after LOCKED_SENSOR_READY.
     * No private motion callback is invoked: SensorManager must deliver the event while off.
     * Capture mixed emulator audio separately; player state alone does not establish a cue.
     */
    @Test fun lockedScreenSensorSnoozeResumesAnExpiredPlayingBook() {
        org.junit.Assume.assumeTrue("Requires coordinated emulator sensor injection and output capture",
            InstrumentationRegistry.getArguments().getString("externalSensorInjection") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName == "app.mybooks.redesignqa")
        val power = context.getSystemService(android.os.PowerManager::class.java)
        val fixture = File(context.cacheDir, "locked-snooze-book.wav")
        val samples = 22_050 * 30
        val bytes = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(22_050).putInt(44_100).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(samples * 2)
        repeat(samples) { bytes.putShort((sin(it * 2 * Math.PI * 220 / 22_050) * 3_000).toInt().toShort()) }
        fixture.writeBytes(bytes.array())
        lateinit var player: ExoPlayer
        lateinit var sleep: SleepController
        fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)
        fun await(message: String, condition: () -> Boolean) {
            val until = SystemClock.elapsedRealtime() + 20_000
            while (SystemClock.elapsedRealtime() < until) {
                var ready = false
                main { ready = condition() }
                if (ready) return
                SystemClock.sleep(50)
            }
            fail(message)
        }
        main {
            val preferences = Preferences(context)
            preferences.update(preferences.state.value.copy(sleepSnoozeSound = true, shakeSnooze = true, autoSleep = false))
            player = ExoPlayer.Builder(context).build()
            sleep = SleepController(context, preferences)
            sleep.attach(player)
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(fixture)))
            player.prepare(); player.play()
        }
        try {
            await("Book must actually play", { player.isPlaying && player.currentPosition > 200 })
            instrumentation.uiAutomation.executeShellCommand("input keyevent 223").close()
            await("Screen must be off before sensor injection", { !power.isInteractive })
            for (expired in listOf(false, true)) {
                main {
                    sleep.start(1)
                    SleepController::class.java.getDeclaredField("deadline").apply { isAccessible = true }
                        .set(sleep, SystemClock.elapsedRealtime() + if (expired) -1 else 20_000)
                    sleep.tick()
                    if (expired) {
                        assertTrue(sleep.state.value.expired)
                        sleep.tick() // Service's next tick registers the expired-window sensor listener.
                    } else assertTrue("Near-expiry book must still play", player.isPlaying)
                }
                val stage = if (expired) "EXPIRED" else "PLAYING"
                android.util.Log.i("SnoozeEvidence", "LOCKED_SENSOR_READY_$stage")
                await("Sensor-delivered $stage motion must snooze while screen remains off", {
                    !sleep.state.value.expired && (sleep.state.value.remainingSeconds ?: 0) > 30 && player.isPlaying
                })
                assertFalse("Motion snooze must not wake the screen", power.isInteractive)
                main { android.util.Log.i("SnoozeEvidence", "LOCKED_SENSOR_RESUMED_$stage position=${player.currentPosition}") }
                SystemClock.sleep(2_200) // Capture cue completion and pass motion debounce before the next stage.
            }
        } finally {
            main { sleep.detach(); player.release() }
            instrumentation.uiAutomation.executeShellCommand("input keyevent 224").close()
            fixture.delete()
        }
    }

    @Test fun manualAndMotionSnoozePlayOneCueAndRestoreTheBookVolume() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName == "app.mybooks.redesignqa") { "Isolated QA package required" }
        lateinit var player: ExoPlayer
        lateinit var sleep: SleepController
        lateinit var preferences: Preferences
        val fixture = File(context.cacheDir, "snooze-book.wav")
        val samples = 22_050 * 15
        val bytes = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(22_050).putInt(44_100).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(samples * 2)
        repeat(samples) { bytes.putShort((sin(it * 2 * Math.PI * 220 / 22_050) * 3_000).toInt().toShort()) }
        fixture.writeBytes(bytes.array())
        instrumentation.runOnMainSync {
            preferences = Preferences(context)
            preferences.update(preferences.state.value.copy(sleepSnoozeSound = true, shakeSnooze = false))
            player = ExoPlayer.Builder(context).build()
            sleep = SleepController(context, preferences)
            sleep.attach(player)
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(fixture)))
            player.prepare()
        }
        fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)
        fun awaitVolume(expected: Float, timeoutMs: Long = 3_000) {
            val end = SystemClock.elapsedRealtime() + timeoutMs
            var volume = -1f
            do {
                main { volume = player.volume }
                if (kotlin.math.abs(expected - volume) < .001f) return
                SystemClock.sleep(10)
            } while (SystemClock.elapsedRealtime() < end)
            var diagnostic = ""
            main {
                diagnostic = listOf("dingReady", "dingUntil").joinToString { name ->
                    "$name=" + SleepController::class.java.getDeclaredField(name).apply { isAccessible = true }.get(sleep)
                } + ", now=" + SystemClock.elapsedRealtime()
            }
            assertEquals("Snooze volume; $diagnostic", expected, volume, .001f)
        }
        try {
            // Manual snooze is also allowed immediately after construction, before SoundPool loading completes.
            main { sleep.start(5); sleep.snooze() }
            awaitVolume(.12f, 6_000) // Five-second load policy plus scheduling margin; an actual stream must duck.
            main { sleep.tick(); assertEquals(.12f, player.volume, .001f) }
            awaitVolume(1f)
            val playingDeadline = SystemClock.elapsedRealtime() + 3_000
            var playing = false
            while (!playing && SystemClock.elapsedRealtime() < playingDeadline) {
                main { playing = player.isPlaying }
                if (!playing) SystemClock.sleep(10)
            }
            assertTrue("Actual book fixture must play before motion/expired snooze", playing)
            main {
                // The motion entry point uses precisely the same cue after the timer has expired.
                SleepController::class.java.getDeclaredField("deadline").apply { isAccessible = true }.set(sleep, SystemClock.elapsedRealtime() - 1)
                sleep.tick()
                assertTrue(sleep.state.value.expired)
                SleepController::class.java.getDeclaredMethod("motionSnooze", Long::class.javaPrimitiveType).apply { isAccessible = true }
                    .invoke(sleep, SystemClock.elapsedRealtime())
                assertEquals(.12f, player.volume, .001f)
                assertFalse(sleep.state.value.expired)
            }
            awaitVolume(1f)
            main {
                preferences.update(preferences.state.value.copy(sleepSnoozeSound = false))
                sleep.snooze()
                assertEquals(1f, player.volume, .001f)
                preferences.update(preferences.state.value.copy(sleepSnoozeSound = true))
                sleep.snooze()
                assertEquals(.12f, player.volume, .001f)
                sleep.cancel()
                assertEquals(1f, player.volume, .001f)
            }
            SystemClock.sleep(400)
            main { assertEquals(1f, player.volume, .001f) }
        } finally { main { sleep.detach(); player.release() }; fixture.delete() }
    }
}
