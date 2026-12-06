package app.mybooks.playback

import android.content.ComponentName
import android.net.Uri
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.R
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.pow

@RunWith(AndroidJUnit4::class)
class SoundPlaybackIntegrationTest {
    /** Generated tone only. Run on the disposable emulator, never on a device holding real accounts. */
    @Test fun soundChangesKeepPlaybackAndComposeSleepPitch() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val app = context.applicationContext as AudiobookApp
        val file = File(context.cacheDir, "sound-check-${UUID.randomUUID()}.wav")
        instrumentation.context.assets.open("playback-check.wav").use { input -> file.outputStream().use { input.copyTo(it) } }
        val book = Book(title = "Sound pipeline check", tracks = listOf(AudioTrack(Uri.fromFile(file).toString(), file.name, 4000)))
        app.library.dao.save(book)
        val future = withContext(Dispatchers.Main) {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, AudioService::class.java))).buildAsync()
        }
        val controller = withContext(Dispatchers.IO) { future.get(10, TimeUnit.SECONDS) }
        var connection: PlaybackConnection? = null
        suspend fun await(condition: () -> Boolean) = withTimeout(10_000) {
            while (!withContext(Dispatchers.Main) { condition() }) delay(50)
        }
        try {
            withContext(Dispatchers.Main) {
                app.sound.reset()
                app.sleep.setSleepMode(false)
                app.sleep.setSpeed(1.25f)
                connection = PlaybackConnection(context).also { it.play(book) }
                controller.repeatMode = Player.REPEAT_MODE_ALL
            }
            await { controller.isPlaying && controller.currentPosition > 200 }
            if (context.packageName == "app.mybooks.redesignqa") {
                // Notification publication follows playback asynchronously; position alone is too early.
                await { context.getSystemService(android.app.NotificationManager::class.java).activeNotifications.any {
                    it.notification.category == android.app.Notification.CATEGORY_TRANSPORT
                } }
                val posted = context.getSystemService(android.app.NotificationManager::class.java).activeNotifications.first {
                    it.notification.category == android.app.Notification.CATEGORY_TRANSPORT
                }.notification
                assertEquals(R.drawable.ic_notification_books, posted.smallIcon.resId)
                File(context.getExternalFilesDir(null), "media-notification-icon.txt").writeText(
                    "smallIcon=${context.resources.getResourceName(posted.smallIcon.resId)}; type=${posted.smallIcon.type}; mediaSession=${posted.extras.containsKey(android.app.Notification.EXTRA_MEDIA_SESSION)}")
                val hold = InstrumentationRegistry.getArguments().getString("mediaCaptureHoldMs")?.toLongOrNull() ?: 0L
                if (hold > 0) delay(hold.coerceAtMost(15_000))
                instrumentation.uiAutomation.executeShellCommand("cmd statusbar expand-notifications").close()
                instrumentation.waitForIdleSync()
                delay(350) // Allow the system shade animation to settle before capturing the actual media card.
                val bitmap = instrumentation.uiAutomation.takeScreenshot()
                File(context.getExternalFilesDir(null), "media-card-playing.png").outputStream().use {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
                bitmap.recycle()
                instrumentation.uiAutomation.executeShellCommand("cmd statusbar collapse").close()
            }
            withContext(Dispatchers.Main) {
                app.sound.setBand(0, -8f)
                app.sound.setBand(4, -4f)
                app.sound.setBalance(.5f)
                app.sound.setLoudness(3)
                app.sound.setPitch(-2f)
            }
            val pitch = 2f.pow(-2f / 12f)
            await { abs(controller.playbackParameters.pitch - pitch) < .001f && controller.isPlaying }
            withContext(Dispatchers.Main) {
                assertEquals(1.25f, controller.playbackParameters.speed, .001f)
                app.sleep.setSpeed(1.5f)
            }
            await { abs(controller.playbackParameters.speed - 1.5f) < .001f }
            withContext(Dispatchers.Main) {
                assertEquals(pitch, controller.playbackParameters.pitch, .001f)
                app.sleep.setSleepMode(true)
                assertEquals("sleep preference alone does not change pitch", pitch, controller.playbackParameters.pitch, .001f)
                app.sleep.start(5)
            }
            await { abs(controller.playbackParameters.pitch - pitch * app.preferences.state.value.sleepPitch) < .001f }
            withContext(Dispatchers.Main) {
                assertEquals(app.preferences.state.value.sleepSpeed, controller.playbackParameters.speed, .001f)
                app.sleep.setSleepMode(false)
                app.sound.setEnabled(false)
            }
            await { abs(controller.playbackParameters.pitch - pitch) < .001f && controller.isPlaying }
            withContext(Dispatchers.Main) {
                assertEquals(1.5f, controller.playbackParameters.speed, .001f)
                assertNull(controller.playerError)
                app.sound.reset()
            }
            await { abs(controller.playbackParameters.pitch - 1f) < .001f }
        } finally {
            withContext(Dispatchers.Main) {
                app.sound.reset(); app.sleep.cancel(); app.sleep.setSleepMode(false); app.sleep.setSpeed(1f)
                controller.repeatMode = Player.REPEAT_MODE_OFF
                connection?.stop(); connection?.release(); MediaController.releaseFuture(future)
            }
            file.delete()
        }
    }

    /**
     * Dragging the pitch slider back and forth froze playback: Media3's Sonic drain, run on every
     * speed/pitch change, could spin forever on the playback thread. Recorded speech froze far more
     * readily than generated audio; pass `-e pitchAudio <file readable by the app>` to use a recording.
     */
    @Test fun rapidPitchChangesKeepPlaybackMoving() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val app = context.applicationContext as AudiobookApp
        val recording = InstrumentationRegistry.getArguments().getString("pitchAudio")?.let(::File)
        val file = recording ?: File(context.cacheDir, "pitch-sweep-${UUID.randomUUID()}.wav").also { writeVoiceLikeWav(it, seconds = 8) }
        val book = Book(title = "Pitch sweep check", tracks = listOf(AudioTrack(Uri.fromFile(file).toString(), file.name, 0)))
        app.library.dao.save(book)
        val future = withContext(Dispatchers.Main) {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, AudioService::class.java))).buildAsync()
        }
        val controller = withContext(Dispatchers.IO) { future.get(10, TimeUnit.SECONDS) }
        var connection: PlaybackConnection? = null
        suspend fun await(condition: () -> Boolean) = withTimeout(10_000) {
            while (!withContext(Dispatchers.Main) { condition() }) delay(50)
        }
        suspend fun position() = withContext(Dispatchers.Main) { controller.currentMediaItemIndex to controller.currentPosition }
        try {
            withContext(Dispatchers.Main) {
                app.sound.reset(); app.sleep.cancel(); app.sleep.setSleepMode(false); app.sleep.setSpeed(1f)
                connection = PlaybackConnection(context).also { it.play(book) }
                controller.repeatMode = Player.REPEAT_MODE_ALL
            }
            await { controller.isPlaying && controller.currentPosition > 200 }
            // Slider sweeps over every half step from -6 to +6 and back. Media3 keeps reporting
            // PLAYING while frozen, so require the position itself to keep moving.
            val sweep = (-12..12).map { it / 2f }.let { it + it.reversed() }
            repeat(4) { block ->
                repeat(2) { for (semitones in sweep) { withContext(Dispatchers.Main) { app.sound.setPitch(semitones) }; delay(20) } }
                val before = position()
                delay(700)
                assertNotEquals("Playback position froze after ${(block + 1) * 2} pitch sweeps", before, position())
            }
            withContext(Dispatchers.Main) { app.sound.reset() }
            val before = position()
            delay(700)
            assertNotEquals("Playback position froze after resetting pitch", before, position())
            withContext(Dispatchers.Main) { assertTrue(controller.isPlaying); assertNull(controller.playerError) }
        } finally {
            withContext(Dispatchers.Main) {
                app.sound.reset(); app.sleep.setSpeed(1f)
                controller.repeatMode = Player.REPEAT_MODE_OFF
                connection?.stop(); connection?.release(); MediaController.releaseFuture(future)
            }
            if (recording == null) file.delete()
        }
    }

    /** 16-bit 44.1 kHz stereo with a gliding buzz plus noise, so Sonic finds varying pitch periods like speech. */
    private fun writeVoiceLikeWav(file: File, seconds: Int) {
        val rate = 44_100; val frames = rate * seconds; val random = java.util.Random(7)
        val data = java.nio.ByteBuffer.allocate(frames * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (t in 0 until frames) {
            val time = t.toDouble() / rate
            val f0 = 110 + 60 * kotlin.math.sin(time * 3)
            val v = .6 * kotlin.math.sign(kotlin.math.sin(2 * Math.PI * f0 * time)) * (.5 + .5 * kotlin.math.sin(time * 9)) + .3 * random.nextGaussian()
            val sample = (v * 9000).toInt().coerceIn(-32768, 32767).toShort()
            data.putShort(sample).putShort(sample)
        }
        val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + data.capacity()).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(2).putInt(rate).putInt(rate * 4).putShort(4).putShort(16)
            .put("data".toByteArray()).putInt(data.capacity())
        file.outputStream().use { it.write(header.array()); it.write(data.array()) }
    }
}
