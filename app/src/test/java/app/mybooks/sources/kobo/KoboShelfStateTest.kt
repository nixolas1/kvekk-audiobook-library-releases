package app.mybooks.sources.kobo

import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.downloads.*
import org.junit.Assert.*
import org.junit.Test

class KoboShelfStateTest {
    @Test fun exactOwnedRecordingRecognizesAudioAttachedToAnotherSavedSource() {
        val revision = "owned-recording"
        val attached = Book(id = "original-saved", title = "Same work", sourceId = "local",
            acquisitionSourceId = "kobo", acquisitionUri = "kobo:${KoboDownloadReference.encode("original-saved", revision)}",
            tracks = listOf(AudioTrack("file:///owned.m4b", "Owned.m4b")))
        val unrelated = Book(id = "another-recording", title = "Same work", sourceId = "kobo", sourceBookId = "other-revision")
        assertEquals(attached, koboShelfBook(revision, listOf(unrelated, attached)))
        assertNull(koboShelfBook(revision, listOf(unrelated)))
    }

    @Test fun playableExactRecordingTakesPrecedenceOverItsEmptyMetadataEntry() {
        val empty = Book(id = "metadata", title = "Sample", sourceId = "kobo", sourceBookId = "owned-recording")
        val playable = empty.copy(id = "playable", tracks = listOf(AudioTrack("file:///sample.m4b", "Sample.m4b")))
        assertEquals(playable, koboShelfBook("owned-recording", listOf(empty, playable)))
    }

    @Test fun activeQueueStatusTakesPrecedenceAndCancelledJobsAllowAnotherRequest() {
        fun job(id: String, state: String, revision: String = "owned-recording") = TransferJob(id, "Sample",
            "kobo:${KoboDownloadReference.encode("saved", revision)}", TransferKind.HTTP_SET, state)
        val failed = job("failed", TransferStates.FAILED)
        val active = job("active", TransferStates.DOWNLOADING)
        assertEquals(active, koboShelfJob("owned-recording", listOf(failed, active)))
        assertNull(koboShelfJob("owned-recording", listOf(job("cancelled", TransferStates.CANCELLED), job("other", TransferStates.DOWNLOADING, "other-recording"))))
    }
}
