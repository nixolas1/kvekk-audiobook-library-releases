package app.mybooks.ui

import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadNamesTest {
    @Test fun namesComeFromDecodedFileOrMagnetWithoutQueryCredentials() {
        assertEquals("A New Book", suggestedDownloadTitle("https://example.com/A%20New%20Book.m4b?token=secret"))
        assertEquals("A New Book", suggestedDownloadTitle("magnet:?xt=urn:btih:abc&dn=A%20New%20Book"))
        assertEquals("Audiobook", suggestedDownloadTitle("https://example.com/requestdl?token=secret&name=private"))
    }
    @Test fun specificTitleSurvivesAnOlderGenericLibraryTitle() {
        assertEquals("Portal to Nova Roma: Empire", downloadDisplayTitle("Portal to Nova Roma: Empire", "Portal to Nova Roma"))
        assertEquals("Portal to Nova Roma: Empire", downloadDisplayTitle("Portal to Nova Roma", "Portal to Nova Roma: Empire"))
        assertEquals("Saved title", downloadDisplayTitle("Queued title", "Saved title"))
    }

    @Test fun downloadedSizeUsesOnlyCompleteMeasuredTracks() {
        val tracks = listOf(AudioTrack("file:///one", "one", sizeBytes = 400), AudioTrack("file:///two", "two", sizeBytes = 600))
        assertEquals(1000L, downloadedSizeBytes(Book(title = "Book", tracks = tracks, sizeBytes = 9000)))
        assertEquals(0L, downloadedSizeBytes(Book(title = "Book", tracks = tracks + AudioTrack("file:///unknown", "unknown"), sizeBytes = 9000)))
        assertEquals(0L, downloadedSizeBytes(Book(title = "Book", sizeBytes = 9000)))
    }
}
