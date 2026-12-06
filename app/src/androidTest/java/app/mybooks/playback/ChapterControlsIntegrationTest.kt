package app.mybooks.playback

import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.downloads.AudibleAudioConverter
import kotlinx.coroutines.*
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Generated audio only. Run on a disposable emulator: these tests create temporary library records. */
@RunWith(AndroidJUnit4::class)
class ChapterControlsIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val app get() = context.applicationContext as AudiobookApp
    private val keepFixture get() = InstrumentationRegistry.getArguments().getString("keepChapterFixture") == "true"

    private suspend fun fixture(dir: File): File {
        dir.mkdirs()
        val input = File(dir, "generated.aaxc")
        instrumentation.context.assets.open("audible-fixture/fixture.aaxc").use { source -> input.outputStream().use(source::copyTo) }
        val keys = JSONObject(instrumentation.context.assets.open("audible-fixture/fixture.json").bufferedReader().readText())
        return File(dir, "Two chapters.m4b").also { AudibleAudioConverter().convert(input, it, keys.getString("key"), keys.getString("iv")) }
    }

    @Test fun embeddedChaptersWorkThroughFileAndSaf() = runBlocking {
        val dir = File(context.filesDir, "chapter-test-${UUID.randomUUID()}")
        var uri: Uri? = null
        try {
            val file = fixture(dir)
            val probe = FfprobeChapterProbe(context)
            val direct = probe.probe(ChapterTrack(0, Uri.fromFile(file).toString(), file.name))!!
            assertEquals(2, direct.chapters.size)
            assertEquals(3000L, direct.chapters[1].startMs)
            assertEquals("Chapter 2", direct.chapters[1].title)
            assertTrue(direct.durationMs!! in 5900..6200)
            uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "Chapter test ${UUID.randomUUID()}.m4b")
                put(MediaStore.Downloads.MIME_TYPE, "audio/mp4")
                put(MediaStore.Downloads.IS_PENDING, 1)
            })!!
            context.contentResolver.openOutputStream(uri!!)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            context.contentResolver.update(uri!!, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            val saf = probe.probe(ChapterTrack(0, uri.toString(), "SAF chapters.m4b"))!!
            assertEquals(direct.chapters, saf.chapters)
            if (keepFixture) app.library.dao.save(Book(title = "Embedded chapter check", tracks = listOf(AudioTrack(uri.toString(), "Two chapters.m4b", 6000))))
        } finally {
            if (!keepFixture) { uri?.let { context.contentResolver.delete(it, null, null) }; dir.deleteRecursively() }
        }
    }

    @Test fun selectingChaptersCrossesFilesAndPreservesPause() = runBlocking {
        org.junit.Assume.assumeTrue(context.packageName == "app.mybooks.redesignqa")
        val dir = File(context.filesDir, "chapter-controls-${UUID.randomUUID()}")
        var connection: PlaybackConnection? = null
        var fixtureBook: Book? = null
        suspend fun awaitStage(stage: String, timeoutMs: Long = 5_000, ready: () -> Boolean) {
            try { withTimeout(timeoutMs) { while (!ready()) delay(50) } }
            catch (failure: kotlinx.coroutines.TimeoutCancellationException) {
                val state = connection!!.state.value
                throw AssertionError("$stage: track=${state.trackIndex}, chapter=${state.currentChapterIndex}, position=${state.positionMs}, playing=${state.playing}, loading=${state.loading}, titles=${state.chapters.map { it.title }}, error=${state.error}", failure)
            }
            android.util.Log.i("ChapterEvidence", "$stage passed")
        }
        try {
            val first = fixture(dir)
            val second = File(dir, "Second file.m4b").also { first.copyTo(it) }
            val book = Book(title = "Chapter controls check", tracks = listOf(first, second).map { AudioTrack(Uri.fromFile(it).toString(), it.name, 6000) })
            fixtureBook = book
            app.library.dao.save(book)
            withContext(Dispatchers.Main) { connection = PlaybackConnection(context).also { it.play(book) } }
            awaitStage("initial chapters", 20_000) { connection!!.state.value.chapters.size == 4 }
            withContext(Dispatchers.Main) { connection!!.pause(); connection!!.seekChapter(2) }
            awaitStage("paused cross-file seek") { connection!!.state.value.trackIndex == 1 && connection!!.state.value.currentChapterIndex == 2 }
            assertFalse(connection!!.state.value.playing)
            assertTrue(connection!!.state.value.positionMs < 100)
            // The mini/full player custom command consumes the remaining interval in the previous file.
            withContext(Dispatchers.Main) { connection!!.skip(-2000) }
            awaitStage("paused rewind crosses file") { connection!!.state.value.trackIndex == 0 && connection!!.state.value.positionMs in 3900..4200 }
            assertFalse(connection!!.state.value.playing)
            withContext(Dispatchers.Main) { connection!!.seekChapter(2) }
            awaitStage("return to second file") { connection!!.state.value.trackIndex == 1 && connection!!.state.value.positionMs < 100 }
            // A standard Media3/headset transport must take the same book-relative service path.
            val controllerField = PlaybackConnection::class.java.getDeclaredField("controller").apply { isAccessible = true }
            withContext(Dispatchers.Main) {
                (controllerField.get(connection) as androidx.media3.session.MediaController).seekBack()
            }
            awaitStage("remote rewind crosses file") { connection!!.state.value.trackIndex == 0 && connection!!.state.value.positionMs < 100 }
            assertFalse(connection!!.state.value.playing)
            withContext(Dispatchers.Main) { connection!!.seekChapter(2) }
            awaitStage("return after remote rewind") { connection!!.state.value.trackIndex == 1 && connection!!.state.value.positionMs < 100 }
            val paused = connection!!.state.value
            withContext(Dispatchers.Main) { connection!!.setChapterNumbering(ChapterNumbering(1)) }
            awaitStage("numbering applied") { connection!!.state.value.chapters.firstOrNull()?.title == "Intro 1" }
            assertEquals("Chapter 1", connection!!.state.value.chapters[1].title)
            assertEquals(paused.trackIndex, connection!!.state.value.trackIndex)
            assertEquals(paused.currentChapterIndex, connection!!.state.value.currentChapterIndex)
            assertEquals(paused.positionMs, connection!!.state.value.positionMs)
            assertFalse(connection!!.state.value.playing)
            // A new UI connection must recover the book-specific display setting from storage.
            withContext(Dispatchers.Main) { connection!!.release(); connection = PlaybackConnection(context) }
            awaitStage("recreated connection", 20_000) { connection!!.state.value.bookId == book.id && connection!!.state.value.chapters.size == 4 }
            assertEquals(ChapterNumbering(1), connection!!.state.value.chapterNumbering)
            assertEquals("Intro 1", connection!!.state.value.chapters[0].title)
            assertFalse(connection!!.state.value.playing)
            withContext(Dispatchers.Main) { connection!!.seekChapter(1) }
            awaitStage("generated Chapter 1 seek") { connection!!.state.value.currentChapterIndex == 1 }
            assertEquals(0, connection!!.state.value.trackIndex)
            assertTrue(connection!!.state.value.positionMs in 2900..3100)
            assertFalse(connection!!.state.value.playing)
            withContext(Dispatchers.Main) { connection!!.nextChapter() }
            awaitStage("completed paused next chapter") { connection!!.state.value.trackIndex == 1 && connection!!.state.value.currentChapterIndex == 2 && !connection!!.state.value.playing && connection!!.state.value.positionMs < 100 }
            awaitStage("paused ready to resume") { !connection!!.state.value.loading }
            withContext(Dispatchers.Main) { connection!!.toggle() }
            awaitStage("resumed next chapter") { connection!!.state.value.playing && connection!!.state.value.trackIndex == 1 && connection!!.state.value.positionMs >= 300 }
            assertEquals(1, connection!!.state.value.trackIndex)
            assertEquals(2, connection!!.state.value.currentChapterIndex)
            withContext(Dispatchers.Main) { connection!!.skip(-2000) }
            awaitStage("playing rewind crosses file") { connection!!.state.value.playing && connection!!.state.value.trackIndex == 0 && connection!!.state.value.positionMs in 4000..5900 }
            assertNull(connection!!.state.value.error)
        } finally {
            withContext(Dispatchers.Main) { connection?.stop(); connection?.release() }
            if (!keepFixture) {
                fixtureBook?.let { book ->
                    ListeningHistory.get(context).removeBook(book.id)
                    context.getSharedPreferences("chapter-numbering", android.content.Context.MODE_PRIVATE).edit().remove("${book.id}.intros").commit()
                    app.library.dao.removeBook(book)
                }
                dir.deleteRecursively()
            }
        }
    }

    @Test fun naturalEmbeddedChapterHistoryReturnsBeforeTheBoundary() = runBlocking {
        org.junit.Assume.assumeTrue(context.packageName == "app.mybooks.redesignqa")
        val dir = File(context.filesDir, "chapter-history-${UUID.randomUUID()}")
        var connection: PlaybackConnection? = null
        var book: Book? = null
        val history = ListeningHistory.get(context)
        try {
            val audio = fixture(dir)
            val saved = Book(title = "Natural chapter history", tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), audio.name, 6000)))
            book = saved
            app.library.dao.save(saved)
            withContext(Dispatchers.Main) { connection = PlaybackConnection(context).also { it.play(saved) } }
            withTimeout(15_000) {
                while (history.events.value.none { it.bookId == saved.id && it.action == "Chapter changed" }) delay(50)
            }
            withContext(Dispatchers.Main) { connection!!.pause() }
            val transition = history.events.value.last { it.bookId == saved.id && it.action == "Chapter changed" }
            assertEquals("Chapter 1", transition.before!!.chapter)
            assertEquals("Chapter 2", transition.chapter)
            assertTrue(transition.before.positionMs in 0..2999)
            assertTrue(transition.positionMs >= 3000)
            withContext(Dispatchers.Main) { connection!!.returnToHistory(transition) }
            withTimeout(5000) {
                while (history.events.value.none { it.bookId == saved.id && it.action == "Restored from history" }) delay(50)
            }
            assertFalse(connection!!.state.value.playing)
            assertTrue(connection!!.position.value < 3000)
        } finally {
            withContext(Dispatchers.Main) { connection?.stop(); connection?.release() }
            book?.let { app.library.dao.removeBook(it); history.removeBook(it.id) }
            dir.deleteRecursively()
        }
    }

    @Test fun localPlaylistCannotTriggerNetworkDuringChapterProbe() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val file = File(context.cacheDir, "chapter-network-${UUID.randomUUID()}.m3u8")
            try {
                file.writeText("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n${server.url("/must-not-fetch.ts")}\n#EXT-X-ENDLIST\n")
                FfprobeChapterProbe(context, timeoutMs = 2000).probe(ChapterTrack(0, Uri.fromFile(file).toString(), file.name))
                assertEquals(0, server.requestCount)
            } finally { file.delete() }
        }
    }
}
