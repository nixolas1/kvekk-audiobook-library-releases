package app.mybooks.ui

import app.mybooks.sources.AudioPreview
import app.mybooks.sources.BooksellerRecommendation
import app.mybooks.sources.CatalogBook
import org.junit.Assert.*
import org.junit.Test

class BookDetailExtrasTest {
    private fun offer(source: String, id: String) = CatalogBook(source, id, "Same work", "Author",
        preview = AudioPreview(source, id, "https://samples.libro.fm/${id}_sample.m4a", "https://example.test/$source/$id"))

    @Test fun exactDetailPriceReachesOfferAndNeverErasesOrTransfersAnEditionPrice() {
        val book = offer("librofm", "isbn").copy(priceLabel = "USD 10.49")
        assertEquals("USD 7.34", detailRecordingExtras(book, book.copy(priceLabel = "USD 7.34")).priceLabel)
        assertEquals("USD 10.49", detailRecordingExtras(book, book.copy(priceLabel = null)).priceLabel)
        assertEquals(book, detailRecordingExtras(book, book.copy(id = "other", priceLabel = "USD 1.00")))
        assertEquals(book, detailRecordingExtras(book, book.copy(sourceId = "other", priceLabel = "USD 1.00")))
    }

    @Test fun exactDetailDescriptionFillsGapsAndUpgradesTruncatedSnippetsWithoutBorrowingAnotherRecording() {
        val full = "The complete publisher summary that the detail page returned."
        val snippet = "A longer search snippet that the catalog cut off mid-sentence because the list view only shows..."
        assertEquals(full, detailRecordingExtras(offer("librofm", "isbn"), offer("librofm", "isbn").copy(description = full)).description)
        assertEquals(full, detailRecordingExtras(offer("librofm", "isbn").copy(description = "Spice and…"), offer("librofm", "isbn").copy(description = full)).description)
        assertEquals(full, detailRecordingExtras(offer("librofm", "isbn").copy(description = full), offer("librofm", "isbn").copy(description = snippet)).description)
        assertEquals(snippet, detailRecordingExtras(offer("librofm", "isbn").copy(description = snippet), offer("librofm", "isbn").copy(description = "")).description)
        assertEquals("", detailRecordingExtras(offer("librofm", "isbn").copy(description = ""), offer("librofm", "other").copy(description = "Other recording")).description)
        assertEquals("", detailRecordingExtras(offer("librofm", "isbn").copy(description = ""), offer("kobo", "isbn").copy(description = "Other source")).description)
    }

    @Test fun samplesPreferExactPrimaryThenSourceOrderWithoutChangingRecordingFacts() {
        val primary = offer("audible", "asin").copy(narrator = "First narrator", durationMs = 1_000)
        val alternative = offer("librofm", "isbn").copy(narrator = "Other narrator", durationMs = 2_000)
        val choices = detailPreviewOffers(primary, listOf(alternative, primary), listOf("librofm", "audible"))
        assertEquals(listOf(primary, alternative), choices)
        assertEquals("Other narrator", choices.last().narrator)
        assertEquals(1_000L, primary.durationMs)
    }
    @Test fun invalidPreviewIdentityAndMetadataOnlyFallbackNeverBorrowAnotherRecording() {
        val book = offer("audible", "primary").copy(preview = null)
        val wrong = offer("librofm", "owned").copy(preview = AudioPreview("librofm", "different", "https://samples.libro.fm/sample.m4a"))
        assertTrue(detailPreviewOffers(book, listOf(wrong), emptyList()).isEmpty())
    }
    @Test fun recommendationRequiresExactProvenanceAndCompleteAttribution() {
        val book = offer("librofm", "isbn")
        val quote = BooksellerRecommendation("Fixture quote", "Bookseller", "Bookshop", "https://libro.fm/audiobooks/isbn", "librofm", "isbn")
        val recommended = book.copy(booksellerRecommendations = listOf(quote))
        assertEquals(quote, detailBooksellerRecommendation(recommended, emptyList(), emptyList()))
        assertNull(detailBooksellerRecommendation(book.copy(booksellerRecommendations = listOf(quote.copy(recordingId = "other"))), emptyList(), emptyList()))
        assertNull(detailBooksellerRecommendation(book.copy(booksellerRecommendations = listOf(quote.copy(bookshop = ""))), emptyList(), emptyList()))
    }
}
