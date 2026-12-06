package app.mybooks.ui

import app.mybooks.data.Follow
import app.mybooks.data.Book
import app.mybooks.sources.finishedDiscoveryWorkKeys
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.CatalogGroup
import app.mybooks.sources.catalogWorkKey
import org.junit.Assert.*
import org.junit.Test

class DiscoveryDismissalTest {
    private val first = CatalogBook("audible", "1", "First book", "Author")
    private val second = CatalogBook("audible", "2", "Second book", "Author")
    private fun row(book: CatalogBook) = PersonalRow(
        CatalogGroup(catalogWorkKey(book) + ":position", book, listOf(book)), "", "", "",
    )
    private val snapshot = PersonalPage(listOf(
        PersonalShelf("Releases", listOf(row(first), row(second))),
        PersonalShelf("Recommendations", listOf(row(first))),
    ))

    @Test fun dismissalFiltersEveryShelfWithoutWaitingForNewRanking() {
        val displayed = snapshot.withoutWorks(setOf(catalogWorkKey(first)))
        assertEquals(listOf("Releases"), displayed.shelves.map { it.title })
        assertEquals(listOf(second), displayed.shelves.single().rows.map { it.group.book })
        // Reapplying to a stale ranking snapshot must not resurrect the dismissed work.
        assertEquals(displayed, snapshot.withoutWorks(setOf(catalogWorkKey(first))))
    }

    @Test fun newlyReadWorksLeaveStaleShelvesAcrossSourceVariantsImmediately() {
        val read = Book(title = "First book (Unabridged)", author = "Author", finished = true)
        val displayed = snapshot.withoutWorks(finishedDiscoveryWorkKeys(listOf(read)))
        assertEquals(listOf(second), displayed.shelves.single().rows.map { it.group.book })
        assertEquals(listOf("Releases"), displayed.shelves.map { it.title })
    }

    @Test fun recommendationsAndSeriesUseTheSameReadIdentityAcrossCatalogSources() {
        val read = first.copy(series = "Series #1")
        val next = second.copy(series = "Series #2")
        val alreadyRead = Book(title = read.title, author = read.author, series = read.series, finished = true)
        val unreadDuplicate = alreadyRead.copy(id = "other", finished = false)
        val page = preparePersonalPage(listOf(read.copy(sourceId = "other", title = "First book (Unabridged)"), next),
            listOf(alreadyRead, unreadDuplicate), listOf(Follow("author", "Author")), emptyList(), null, null)
            .withoutWorks(finishedDiscoveryWorkKeys(listOf(alreadyRead, unreadDuplicate)))
        assertTrue(page.shelves.flatMap { it.rows }.none { catalogWorkKey(it.group.book) == catalogWorkKey(read) })
        assertEquals(listOf("Second book"), page.shelves.single { it.title == "Next in your series" }.rows.map { it.group.book.title })
    }

    @Test fun failedSaveRestoresOriginalRowsAndLastDismissalEmptiesShelf() {
        snapshot.withoutWorks(setOf(catalogWorkKey(first)))
        assertSame(snapshot, snapshot.withoutWorks(emptySet()))
        assertTrue(snapshot.withoutWorks(setOf(catalogWorkKey(first), catalogWorkKey(second))).shelves.isEmpty())
    }
}
