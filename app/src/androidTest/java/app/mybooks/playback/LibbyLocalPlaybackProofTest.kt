package app.mybooks.playback

import android.content.ComponentName
import android.os.Bundle
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.TransferStates
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

/** Actual retained QA loan only; never creates, deletes or disconnects an account or book. */
@RunWith(AndroidJUnit4::class)
class LibbyLocalPlaybackProofTest {
    @Test fun publishedActualLoanPlaysLocallyAndPreservesItsStartingPosition() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "app.mybooks.reviewqa")
        val app = context.applicationContext as AudiobookApp
        val title = JSONObject(File(context.cacheDir, "libby-actual-audio-proof/metadata.json").readText())
            .getJSONObject("title").getString("main")
        val job = app.transfers.jobs.value.first { it.kind == TransferKind.LIBBY && it.title == title && it.state == TransferStates.READY }
        val book = app.library.dao.allBooks().single { it.acquisitionId == job.id }
        val startTrack = book.trackIndex
        val startPosition = book.positionMs
        val future = withContext(Dispatchers.Main) {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, AudioService::class.java))).buildAsync()
        }
        val controller = withContext(Dispatchers.IO) { future.get(15, TimeUnit.SECONDS) }
        var connection: PlaybackConnection? = null
        var actualMime: String? = null
        try {
            withContext(Dispatchers.Main) { connection = PlaybackConnection(context).also { it.play(book) } }
            withTimeout(30_000) {
                while (!withContext(Dispatchers.Main) { controller.isPlaying && controller.currentPosition > startPosition + 500 }) delay(50)
            }
            val raw = withContext(Dispatchers.Main) {
                val field = SleepController::class.java.getDeclaredField("player").apply { isAccessible = true }
                requireNotNull(field.get(app.sleep) as? Player)
            }
            val first = withContext(Dispatchers.Main) {
                assertNull(raw.playerError)
                assertTrue(raw.isPlaying)
                assertEquals(book.tracks[startTrack].uri, raw.currentMediaItem?.localConfiguration?.uri.toString())
                actualMime = raw.currentTracks.groups.asSequence().flatMap { group -> (0 until group.length).asSequence().map { group.getTrackFormat(it).sampleMimeType } }.firstOrNull { it == "audio/mpeg" || it == "audio/mp4a-latm" }
                assertNotNull("Native decoder exposes MP3 or AAC audio", actualMime)
                raw.currentPosition to controller.currentPosition
            }
            delay(2500)
            val last = withContext(Dispatchers.Main) { raw.currentPosition to controller.currentPosition }
            assertTrue("Raw local Media3 clock advances", last.first - first.first > 500)
            assertTrue("Controller clock advances", last.second - first.second > 500)
            val readinessFuture = withContext(Dispatchers.Main) { controller.sendCustomCommand(AudioReadinessCommands.command, Bundle.EMPTY) }
            val readiness = withContext(Dispatchers.IO) { readinessFuture.get(5, TimeUnit.SECONDS).extras }
            assertFalse("Audio output completed its readiness gate", readiness.getBoolean(AudioReadinessCommands.PENDING))
            File(context.cacheDir, "libby-actual-audio-proof/local-playback-proof.json").writeText(JSONObject()
                .put("localUriMatchedPublishedTrack", true).put("audioMime", actualMime)
                .put("rawAdvanceMs", last.first - first.first).put("controllerAdvanceMs", last.second - first.second)
                .put("readinessPending", false).put("audioPositionMs", readiness.getLong(AudioReadinessCommands.POSITION))
                .put("bookDurationMs", book.durationMs).put("trackCount", book.tracks.size).toString())
        } finally {
            withContext(Dispatchers.Main) {
                controller.pause()
                controller.seekTo(startTrack, startPosition)
                connection?.release()
                controller.release()
            }
            delay(300)
            app.library.dao.progress(book.id, startTrack, startPosition, book.lastPlayedAt)
        }
    }
}
