package app.mybooks.sources

import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecordingExtrasTest {
    @Test fun existingCatalogJsonKeepsOptionalExtrasAbsent() {
        val book = Json.decodeFromString<CatalogBook>("""{"sourceId":"librofm","id":"9780593825969","title":"Fixture","author":"Fixture author"}""")
        assertNull(book.preview)
        assertTrue(book.booksellerRecommendations.isEmpty())
    }
    @Test fun extrasRoundTripRetainsProviderRecordingAndAttributionWithoutCreatingAudio() {
        val book = CatalogBook("librofm", "9780593825969", "Fixture", "Fixture author",
            preview = AudioPreview("librofm", "9780593825969", "https://samples.libro.fm/9780593825969_sample.m4a"),
            booksellerRecommendations = listOf(BooksellerRecommendation("Fixture quote", "Reader", "Bookshop", "https://libro.fm/audiobooks/9780593825969", "librofm", "9780593825969")))
        val decoded = Json.decodeFromString<CatalogBook>(Json.encodeToString(book))
        assertEquals(book, decoded)
        assertNull(decoded.preview?.durationMs)
        assertNull(decoded.audioUrl)
        assertNull(decoded.audioKind)
    }
}
