package app.mybooks.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import app.mybooks.sources.CatalogBook

class GoodreadsRatingTest {
    @Test fun `Audible rating takes priority only on Audible recordings`() {
        val book = CatalogBook("audible.owned", "B000000001", "T", "A",
            goodreadsRating = 4.1, goodreadsRatingCount = 200, goodreadsUrl = "https://www.goodreads.com/book/show/1",
            audibleRating = 4.8, audibleRatingCount = 50, audibleUrl = "https://www.audible.com/pd/B000000001")
        assertEquals("Audible", preferredBookRating(book)?.provider)
        assertEquals("Goodreads", preferredBookRating(book.copy(audibleRating = null))?.provider)
        assertEquals("Goodreads", preferredBookRating(book.copy(sourceId = "other"))?.provider)
    }

    @Test fun unsafeLinksDoNotMakeOfflineScoresClickable() {
        val book = CatalogBook("other", "1", "Title", "Author", goodreadsRating = 4.2,
            goodreadsRatingCount = 10, goodreadsUrl = "intent://untrusted")
        org.junit.Assert.assertNull(inlineRating(book)?.url)
        assertEquals(4.2, inlineRating(book)?.rating)
        org.junit.Assert.assertNull(preferredBookRating(book))
    }

    @Test fun `counts stay concise across thresholds`() {
        mapOf(500 to "500", 999 to "999", 1000 to "1k", 1100 to "1.1k", 9900 to "9.9k",
            9999 to "10k", 10100 to "10k", 415198 to "415k", 999500 to "1m", 1250000 to "1.3m").forEach { (input, expected) ->
            assertEquals(input.toString(), expected, compactRatingCount(input))
        }
    }
}
