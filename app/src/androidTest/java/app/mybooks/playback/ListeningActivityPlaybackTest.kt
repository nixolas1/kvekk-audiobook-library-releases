package app.mybooks.playback

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Actual service/Media3 output fixture; run only in disposable redesignqa. */
class ListeningActivityPlaybackTest {
    @Test fun confirmedOutputPersistsMeasuredWallTimeAndPauseAddsNone() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val ledger = ListeningActivityRepository.get(app)
        val audio = File(app.cacheDir, "activity-output.wav")
        instrumentation.context.assets.open("playback-check.wav").use { input -> audio.outputStream().use(input::copyTo) }
        val book = Book(id = "activity-real-output", title = "Measured output fixture", tracks = List(3) { AudioTrack(Uri.fromFile(audio).toString(), "Part ${it + 1}", 4000) })
        var connection: PlaybackConnection? = null
        fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)
        fun await(condition: () -> Boolean) {
            val until = SystemClock.elapsedRealtime() + 15_000
            while (!condition()) { assertTrue("Timed out: ${connection?.state?.value}", SystemClock.elapsedRealtime() < until); Thread.sleep(50) }
        }
        try {
            runBlocking { ledger.clear(); ledger.setEnabled(true); app.library.dao.save(book) }
            main { connection = PlaybackConnection(app); connection!!.play(book) }
            await { connection!!.state.value.bookId == book.id && connection!!.state.value.playing }
            val started = SystemClock.elapsedRealtime()
            await { connection!!.state.value.trackIndex >= 1 && connection!!.state.value.positionMs >= 1000 }
            main { connection!!.pause() }
            await { !connection!!.state.value.playing }
            val elapsed = SystemClock.elapsedRealtime() - started
            runBlocking { ledger.checkpoint() }
            val measured = ledger.state.value.days.sumOf { it.durationMs }
            assertTrue("Confirmed output should produce real persisted time: $measured", measured >= 2000)
            assertTrue("Position/speed must not inflate wall time ($measured vs $elapsed)", measured <= elapsed + 2000)
            Thread.sleep(1200)
            runBlocking { ledger.checkpoint() }
            assertEquals(measured, ledger.state.value.days.sumOf { it.durationMs })
            main { connection!!.toggle() }
            await { runBlocking { app.library.dao.book(book.id) }?.finished == true }
            runBlocking { ledger.checkpoint() }
            assertTrue(ledger.state.value.completions.any { it.kind == "playback" })
            val finished = runBlocking { app.library.dao.book(book.id) }!!
            runBlocking { ledger.clear() }
            assertTrue(ledger.state.value.days.isEmpty())
            assertTrue(runBlocking { app.library.dao.book(book.id) }!!.finished)
            assertEquals(finished.positionMs, runBlocking { app.library.dao.book(book.id) }!!.positionMs)
        } finally {
            main { connection?.stop(); connection?.release() }
            app.stopService(Intent(app, AudioService::class.java))
            runBlocking { ledger.clear(); app.library.dao.removeBook(book) }
            ListeningHistory.get(app).removeBook(book.id); audio.delete()
        }
    }
}
