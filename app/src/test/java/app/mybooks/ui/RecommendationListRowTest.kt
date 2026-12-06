package app.mybooks.ui

import app.mybooks.sources.CatalogBook
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class RecommendationListRowTest {
    private val today = LocalDate.of(2026, 11, 9)
    private val book = CatalogBook("audible", "a", "Title", "Author")

    @Test fun tagsAreTrimmedFilteredDeduplicatedAndLimitedInProviderOrder() {
        assertEquals(listOf("Fantasy", "Satire", "LitRPG", "Adventure"), recommendationTags(book.copy(
            tags = listOf(" ", "42", "123", "SF", " Fantasy ", "fantasy", "Satire", "LitRPG", "Adventure", "Comedy"))))
        assertTrue(recommendationTags(book).isEmpty())
    }

    @Test fun releaseWordingUsesExactRecordingDatesIncludingToday() {
        assertEquals("Released 1 Nov 2026", recommendationRelease(book.copy(releaseDate = "2026-11-01"), today))
        assertEquals("Released 9 Nov 2026", recommendationRelease(book.copy(releaseDate = "2026-11-09"), today))
        assertEquals("Releases 1 Dec 2026", recommendationRelease(book.copy(releaseDate = "2026-12-01"), today))
        assertNull(recommendationRelease(book.copy(sourceId = "goodreads", releaseDate = "2026-11-01"), today))
        assertNull(recommendationRelease(book.copy(releaseDate = "2026-11"), today))
        assertNull(recommendationRelease(book, today))
    }

    @Test fun inlineRatingPrefersValidAudibleAndFormatsOneDecimalWithoutRequiringCountOrLink() {
        val rating = inlineRating(book.copy(audibleRating = 4.679999, goodreadsRating = 4.12))!!
        assertEquals("Audible", rating.provider)
        assertEquals("4.7", rating.displayValue)
        assertNull(rating.count)
        assertNull(rating.url)
        val fallback = inlineRating(book.copy(audibleRating = 5.1, goodreadsRating = 4.12,
            goodreadsRatingCount = 38210, goodreadsUrl = "https://www.goodreads.com/book/show/a"))!!
        assertEquals("Goodreads", fallback.provider)
        assertEquals("4.1", fallback.displayValue)
        assertEquals(38210, fallback.count)
        assertEquals("https://www.goodreads.com/book/show/a", fallback.url)
        assertNull(inlineRating(book.copy(audibleRating = Double.NaN, goodreadsRating = -1.0)))
        assertEquals("0.0", inlineRating(book.copy(audibleRating = 0.0))!!.displayValue)
        assertEquals("5.0", inlineRating(book.copy(audibleRating = 5.0))!!.displayValue)
    }

    @Test fun preparedRowPreservesVisibleMetadataAndRatingAccessibilityText() {
        val value = book.copy(tags = listOf(" Fantasy ", "fantasy", "Satire", "42"),
            narrator = "Alice, Bob & Carol and Dan", releaseDate = "2026-12-01",
            audibleRating = 4.679999, audibleRatingCount = 38210, audibleUrl = "https://example.test/ratings")
        val row = recommendationRowDisplay(value, today)
        assertEquals("Fantasy · Satire", row.tags)
        assertEquals("Releases 1 Dec 2026", row.release)
        assertEquals(listOf("Alice", "Bob", "Carol") to 1, row.narrators)
        assertEquals(inlineRating(value), row.rating!!.rating)
        assertEquals("4.7", row.rating.value)
        assertEquals("(38k)", row.rating.countLabel)
        assertEquals("4.7 out of 5 stars on Audible, 38210 ratings", row.rating.description)
        val unknown = recommendationRowDisplay(book, today)
        assertNull(unknown.tags)
        assertNull(unknown.release)
        assertNull(unknown.narrators)
        assertNull(unknown.rating)
        val scoreOnly = recommendationRowDisplay(book.copy(goodreadsRating = 4.0, goodreadsRatingCount = 0), today).rating!!
        assertNull(scoreOnly.countLabel)
        assertEquals("4.0 out of 5 stars on Goodreads", scoreOnly.description)
    }

    @Test fun narratorLinksSplitCommonSeparatorsAndDiscardEmptyNames() {
        assertEquals(listOf("Alice", "Bob", "Carol", "Dan"), recommendationNarrators(" Alice, Bob & Carol and Dan, "))
    }

    @Test fun noNarratorsShowsNoNamesOrHiddenCount() {
        assertEquals(emptyList<String>() to 0, visibleNarrators(emptyList()))
    }

    @Test fun threeNarratorsPreserveEveryNameInOrder() {
        val names = listOf("Alice", "Bob", "Carol")
        assertEquals(names to 0, visibleNarrators(names))
    }

    @Test fun fourteenNarratorsShowFirstThreeAndCountElevenHidden() {
        val names = (1..14).map { "Narrator $it" }
        assertEquals(listOf("Narrator 1", "Narrator 2", "Narrator 3") to 11, visibleNarrators(names))
    }
}
