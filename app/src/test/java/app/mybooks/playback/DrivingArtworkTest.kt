package app.mybooks.playback

import org.junit.Assert.*
import org.junit.Test

class DrivingArtworkTest {
    private val authority = "no.nixo.kvekk.driving-art"
    @Test fun keyedUrisRoundTripWithoutExposingSourcePathsOrQueryArguments() {
        listOf("book-id", "id/with:punctuation", "Bøkene").forEach { id ->
            val uri = drivingArtworkUri(id, authority)
            assertEquals(id, drivingArtworkId(uri, authority))
            assertFalse(uri.contains('?'))
        }
    }
    @Test fun arbitraryFilesUrlsAndMalformedRequestsCannotSelectArt() {
        listOf("file:///data/private/cover", "https://example.com/art", "content://other/books/YQ",
            "content://$authority/books/YQ?url=https://example.com", "content://$authority/books/../private",
            "content://$authority/books/YQ/other", "content://$authority/books/", "content://$authority/books/____")
            .forEach { assertNull(it, drivingArtworkId(it, authority)) }
    }
}
