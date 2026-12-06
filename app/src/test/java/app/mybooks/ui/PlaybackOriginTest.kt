package app.mybooks.ui

import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import org.junit.Assert.*
import org.junit.Test

class PlaybackOriginTest {
    private fun book(uri: String, offline: Boolean = false) = Book(title = "Book", sourceId = "audiobookshelf",
        acquisitionKind = "LIBBY", tracks = listOf(AudioTrack(uri, "Book", offlinePackage = offline)))
    @Test fun onlySelectedRemoteTrackGetsOneStreamingLabel() {
        assertEquals("Streaming from My library", playbackOrigin(book("abs://book/0"), 0, "My library"))
        assertEquals("Streaming from Audiobookshelf", playbackOrigin(book("abs://book/0"), 0))
        assertEquals("Streaming from example.test", playbackOrigin(book("https://example.test/book"), 0))
        assertNull(playbackOrigin(book("https://example.test/book"), 1))
    }
    @Test fun localAndOfflineTracksHaveNoOriginDespiteAcquisitionMetadata() {
        listOf("file:///book.mp3", "content://downloads/book", "audible-offline://book/0", "missing:book", "/storage/book.mp3").forEach {
            assertNull(playbackOrigin(book(it), 0, "My library"))
        }
        assertNull(playbackOrigin(book("https://example.test/book", offline = true), 0))
        assertNull(playbackOrigin(book("https:/invalid"), 0))
    }
}
