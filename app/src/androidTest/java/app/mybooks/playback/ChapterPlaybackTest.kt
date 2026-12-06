package app.mybooks.playback

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Chapter state and controls of PlaybackConnection against the real playback service, using two copies of the generated 4 s tone. */
@RunWith(AndroidJUnit4::class)
class ChapterPlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var connection: PlaybackConnection
    private lateinit var book: Book

    @Before fun setUp() {
        val files = (1..2).map { File(context.cacheDir, "chapter-playback-$it.wav").also { f ->
            instrumentation.context.assets.open("playback-check.wav").use { s -> f.outputStream().use { s.copyTo(it) } } } }
        book = Book(title = "Chapter controls", tracks = files.mapIndexed { i, f -> AudioTrack(Uri.fromFile(f).toString(), "Chapter ${i + 1}.wav", 4000) })
        instrumentation.runOnMainSync { connection = PlaybackConnection(context); connection.play(book) }
    }

    @After fun tearDown() { instrumentation.runOnMainSync { connection.stop(); connection.release() } }

    private fun await(timeoutMs: Long = 15_000, condition: (PlaybackState) -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition(connection.state.value)) {
            assertTrue("timed out; state=${connection.state.value}", System.currentTimeMillis() < end); Thread.sleep(100)
        }
    }
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)

    @Test fun chaptersLoadFollowPlaybackAndControlsPreservePlayState() {
        await { it.chapters.size == 2 && it.playing && !it.chaptersLoading }
        val s = connection.state.value
        assertEquals(listOf("Chapter 1", "Chapter 2"), s.chapters.map { it.title }); assertEquals(0, s.currentChapterIndex)
        main { connection.pause() }; await { !it.playing }
        main { connection.nextChapter() }
        await { it.trackIndex == 1 && it.currentChapterIndex == 1 }
        assertFalse("seeking must not resume playback", connection.state.value.playing)
        main { connection.nextChapter() } // last chapter: no-op
        Thread.sleep(700); assertEquals(1, connection.state.value.currentChapterIndex)
        main { connection.seekChapter(1) ; connection.seek(3_500) }
        await { it.positionMs >= 3_400 }
        main { connection.previousChapter() } // >= 3 s into the chapter: restart it
        await { it.positionMs < 1_000 }
        assertEquals(1, connection.state.value.currentChapterIndex)
        main { connection.previousChapter() } // within 3 s: previous chapter
        await { it.trackIndex == 0 && it.currentChapterIndex == 0 }
        assertFalse(connection.state.value.playing)
        main { connection.seekChapter(1); connection.play(book) }
        await { it.playing && it.currentChapterIndex == 1 }
        main { connection.seekChapter(99); connection.seekChapter(-1) } // out of range: ignored
        Thread.sleep(500); assertEquals(1, connection.state.value.currentChapterIndex)
    }

    @Test fun switchingBooksReplacesChaptersAndStopClearsThem() {
        await { it.chapters.size == 2 }
        val other = Book(title = "Other", tracks = listOf(book.tracks[0].copy(name = "Solo.wav")))
        main { connection.play(other) }
        await { it.bookId == other.id && it.chapters.map { c -> c.title } == listOf("Solo") }
        main { connection.stop() }
        assertTrue(connection.state.value.chapters.isEmpty()); assertEquals(-1, connection.state.value.currentChapterIndex)
    }

    @Test fun anotherConnectionPicksUpTheBookAlreadyPlayingInTheService() {
        await { it.chapters.size == 2 && it.playing }
        lateinit var second: PlaybackConnection
        main { second = PlaybackConnection(context) } // a fresh process/Activity only knows what the service is playing
        try {
            val end = System.currentTimeMillis() + 15_000
            while (second.state.value.chapters.size != 2) { assertTrue("no chapters; ${second.state.value}", System.currentTimeMillis() < end); Thread.sleep(100) }
            assertEquals(book.id, second.state.value.bookId)
        } finally { main { second.release() } }
    }
}
