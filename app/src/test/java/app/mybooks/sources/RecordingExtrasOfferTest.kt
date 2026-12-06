package app.mybooks.sources

import org.junit.Assert.*
import org.junit.Test

class RecordingExtrasOfferTest {
    @Test fun groupingNeverTransfersPreviewOrRecommendationToAnotherEdition() {
        val first = CatalogBook("librofm", "9780593825969", "Same title", "Same author", description = "Long work description",
            preview = AudioPreview("librofm", "9780593825969", "https://samples.libro.fm/9780593825969_sample.m4a"),
            booksellerRecommendations = listOf(BooksellerRecommendation("Quote", "Person", "Shop", "https://libro.fm/audiobooks/9780593825969", "librofm", "9780593825969")))
        val second = CatalogBook("audible", "B0CDN8R48B", "Same title", "Same author")
        val group = groupCatalog(listOf(first, second)).single()
        val offer = group.displayOffer(second)
        assertEquals(first.description, offer.description)
        assertNull(offer.preview)
        assertTrue(offer.booksellerRecommendations.isEmpty())
        assertEquals(first.preview, group.displayOffer(first).preview)
    }
}
