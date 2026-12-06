package app.mybooks.playback

import android.content.Intent
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Run in a fresh instrumentation process: this exercises cold startup, with no existing media session. */
class StartupHistoryControlsTest {
    @Test fun restoredIdleBookAcceptsExplicitControlsWithoutStartingPlayback() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        runBlocking { app.library.dao.allBooks().forEach { app.library.dao.removeBook(it) } }
        val audio = File(app.cacheDir, "startup-history.wav")
        instrumentation.context.assets.open("playback-check.wav").use { input -> audio.outputStream().use(input::copyTo) }
        val book = Book(id = "startup-history", title = "Paused startup",
            tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), "Chapter 1", 4000),
                AudioTrack(Uri.fromFile(audio).toString(), "Chapter 2", 4000)),
            trackIndex = 0, positionMs = 1000, lastPlayedAt = System.currentTimeMillis())
        val history = ListeningHistory.get(app)
        history.removeBook(book.id); history.beginPlayback(book.id)
        runBlocking { app.library.dao.save(book) }
        var connection: PlaybackConnection? = null
        fun await(condition: () -> Boolean) {
            val until = System.currentTimeMillis() + 10_000
            while (!condition()) { assertTrue("Timed out: ${connection?.state?.value}", System.currentTimeMillis() < until); Thread.sleep(50) }
        }
        fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)
        try {
            main { connection = PlaybackConnection(app) }
            await { connection!!.state.value.bookId == book.id && connection!!.state.value.chapters.size == 2 }
            assertFalse(connection!!.state.value.playing)
            assertTrue(history.events.value.none { it.bookId == book.id })
            main { connection!!.skip(500) }
            await { history.events.value.lastOrNull { it.bookId == book.id }?.action == "Skip forward" }
            assertEquals(1500L, history.events.value.last { it.bookId == book.id }.positionMs)
            await { runBlocking { app.library.dao.book(book.id) }!!.positionMs == 1500L }
            main { connection!!.seekChapter(1) }
            await { history.events.value.lastOrNull { it.bookId == book.id }?.action == "Chapter selected" }
            val chapter = history.events.value.last { it.bookId == book.id }
            assertEquals(1, chapter.trackIndex)
            main { connection!!.returnToHistory(chapter) }
            await { history.events.value.lastOrNull { it.bookId == book.id }?.action == "Restored from history" }
            assertEquals(1500L, history.events.value.last { it.bookId == book.id }.positionMs)
            main { connection!!.seek(750) }
            await { history.events.value.lastOrNull { it.bookId == book.id }?.action == "Seek" }
            await { runBlocking { app.library.dao.book(book.id) }!!.positionMs == 750L }
            Thread.sleep(600)
            assertFalse(connection!!.state.value.playing)
            assertEquals(750L, connection!!.position.value)
        } finally {
            main { connection?.stop(); connection?.release() }
            app.stopService(Intent(app, AudioService::class.java))
            runBlocking { app.library.dao.removeBook(book) }; history.removeBook(book.id); audio.delete()
        }
    }
}
