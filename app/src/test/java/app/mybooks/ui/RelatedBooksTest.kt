package app.mybooks.ui

import app.mybooks.data.Follow
import app.mybooks.sources.*
import org.junit.Assert.*
import org.junit.Test

class RelatedBooksTest {
    private val books = listOf(
        CatalogBook("fixture", "unknown", "Unknown", "Author", releaseDate = "not-a-date"),
        CatalogBook("fixture", "old", "Zulu", "Author", durationMs = 10, releaseDate = "2000-01-01"),
        CatalogBook("fixture", "new", "Alpha", "Author", durationMs = 20, releaseDate = "2026-10-21"),
    )
    private fun ids(sort: RelatedBookSort) = orderRelatedBooks(groupCatalog(books), sort).map { it.book.id }
    @Test fun ordersReportedDatesAndLengthsWithUnknownLast() {
        assertEquals(listOf("new", "old", "unknown"), ids(RelatedBookSort.NEWEST))
        assertEquals(listOf("old", "new", "unknown"), ids(RelatedBookSort.OLDEST))
        assertEquals(listOf("old", "new", "unknown"), ids(RelatedBookSort.SHORTEST))
        assertEquals(listOf("new", "old", "unknown"), ids(RelatedBookSort.LONGEST))
        assertEquals(listOf("new", "unknown", "old"), ids(RelatedBookSort.TITLE))
        assertEquals(groupCatalog(books), orderRelatedBooks(groupCatalog(books), RelatedBookSort.BEST))
    }
    @Test fun matchesNormalizedFollowsWithoutCrossingContributorKinds() {
        val author = Follow("author", "Charles Stross")
        val duplicate = Follow("author", "charles stross")
        val narrator = Follow("narrator", "Charles Stross")
        assertEquals(listOf(author, duplicate), relatedTargetFollows(DiscoveryTarget("author", "Charles Stross"), listOf(author, duplicate, narrator)))
        assertTrue(relatedTargetFollows(DiscoveryTarget("author", "Other"), listOf(author)).isEmpty())
    }
}
