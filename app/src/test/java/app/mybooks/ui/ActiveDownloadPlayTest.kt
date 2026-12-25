package app.mybooks.ui

import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.downloads.TransferJob
import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.TransferStates
import app.mybooks.playback.AudibleEncryptedPlayback
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ActiveDownloadPlayTest {
    private fun job(id: String, state: String) = TransferJob(
        id = id,
        title = "Sample",
        source = "audible:B000000001.portable",
        kind = TransferKind.AAXC,
        state = state,
    )

    private fun encryptedBook(jobId: String, positionMs: Long = 0, trackIndex: Int = 0, finished: Boolean = false) = Book(
        id = "book-$jobId",
        title = "Sample",
        acquisitionId = jobId,
        tracks = listOf(AudioTrack(AudibleEncryptedPlayback.uri(jobId), "Sample (converting)", offlinePackage = true)),
        positionMs = positionMs,
        trackIndex = trackIndex,
        finished = finished,
    )

    @Test fun returnsNullWhenBookIsMissingOrHasNoAudio() {
        val id = UUID.randomUUID().toString()
        assertNull(activeDownloadPlayableBook(job(id, TransferStates.DOWNLOADING), null))
        assertNull(activeDownloadPlayableBook(job(id, TransferStates.DOWNLOADING), Book(id = "b", title = "Sample")))
    }

    @Test fun returnsEncryptedBookWhileConvertingPublishingOrPaused() {
        val id = UUID.randomUUID().toString()
        val book = encryptedBook(id)
        for (state in listOf(TransferStates.PROCESSING, TransferStates.PUBLISHING, TransferStates.PAUSED)) {
            assertSame(book, activeDownloadPlayableBook(job(id, state), book))
        }
    }

    @Test fun hidesRevokedEncryptedBook() {
        val id = UUID.randomUUID().toString()
        val book = encryptedBook(id)
        AudibleEncryptedPlayback.revoke(id)
        assertNull(activeDownloadPlayableBook(job(id, TransferStates.PROCESSING), book))
    }

    @Test fun labelFollowsPlaybackProgress() {
        val id = UUID.randomUUID().toString()
        assertEquals("Start listening", activeDownloadPlayLabel(encryptedBook(id)))
        assertEquals("Start listening", activeDownloadPlayLabel(encryptedBook(id, positionMs = 30_000, finished = true)))
        assertEquals("Continue listening", activeDownloadPlayLabel(encryptedBook(id, positionMs = 30_000)))
        assertEquals("Continue listening", activeDownloadPlayLabel(encryptedBook(id, trackIndex = 1)))
    }
}
