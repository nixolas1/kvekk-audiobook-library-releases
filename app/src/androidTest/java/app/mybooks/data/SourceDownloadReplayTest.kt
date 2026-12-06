package app.mybooks.data

import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class SourceDownloadReplayTest {
    @Test fun committedSourceDownloadReplaysWithoutReplacingProgressOrDifferentAudio() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val id = "source-replay-${java.util.UUID.randomUUID()}"
        val source = "kobo:$id~owned~request"
        val assets = listOf(AudioTrack("file:///source-replay-fixture.m4b", "fixture.m4b", durationMs = 60_000, managed = true, sizeBytes = 100))
        try {
            app.library.dao.save(Book(id = id, title = "Source replay fixture", author = "Sample author", acquisitionUri = source))
            suspend fun attach(job: String, tracks: List<AudioTrack>) = app.library.acceptDownload(job, "Ignored title", source,
                "HTTP_SET", tracks, "kobo", targetBookId = id, expectedAcquisitionUri = source, requireEmptyAudio = true)
            attach("completed-job", assets)
            val listened = requireNotNull(app.library.dao.book(id)).copy(positionMs = 12_345, finished = true)
            app.library.dao.save(listened)
            attach("completed-job", assets)
            assertEquals(listened, app.library.dao.book(id))
            for ((job, tracks) in listOf("different-job" to assets,
                "completed-job" to listOf(assets.single().copy(uri = "file:///different-source-replay.m4b")))) {
                try { attach(job, tracks); fail("Existing playable audio was replaced") }
                catch (_: IllegalStateException) { }
                assertEquals(listened, app.library.dao.book(id))
            }
        } finally { app.library.dao.book(id)?.let { app.library.dao.removeBook(it) } }
    }
}
