package app.mybooks.ui

import app.mybooks.data.Book
import app.mybooks.data.Follow
import app.mybooks.data.ReleaseState
import app.mybooks.sources.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ForYouShelvesTest {
    private val today = LocalDate.of(2026, 11, 9)
    private val anchor = CatalogBook("audible", "seed", "Finished adventure", "First Author")
    private val next = anchor.copy(id = "next", title = "Another adventure")

    @Test fun namedShelfCannotFallBackToOtherLibraryAuthorsOrPopularity() {
        val unrelated = anchor.copy(id = "other", title = "Other book", author = "Other Author")
        val shelves = forYouReasonShelves(listOf(next, unrelated), listOf(Book(title = "Library", author = "Other Author")),
            listOf(Follow("author", "Other Author")), listOf(Taste(anchor, "liked")), today)
        val causal = shelves.single { it.title.startsWith("Because") }
        assertEquals("Because you liked Finished adventure", causal.title)
        assertEquals(listOf("Another adventure"), causal.rows.map { it.group.book.title })
        assertTrue(forYouReasonShelves(listOf(unrelated), emptyList(), emptyList(), listOf(Taste(anchor, "liked")), today).isEmpty())
    }

    @Test fun finishedSeedWorksWithoutVerdictAndDislikesNeverReturn() {
        val saved = Book(title = anchor.title, author = anchor.author, finished = true)
        assertTrue(forYouReasonShelves(listOf(next), listOf(saved), emptyList(), emptyList(), today).single().title.startsWith("Because you finished"))
        assertTrue(forYouReasonShelves(listOf(next), listOf(saved), emptyList(), listOf(Taste(next, "disliked")), today).isEmpty())
    }

    @Test fun recentAudibleShelfRequiresOwnExactPastDateAndCurrentMarketplace() {
        val recent = next.copy(releaseDate = "2026-11-01", sourceUrl = "https://www.audible.com/pd/next")
        val undated = recent.copy(id = "undated", title = "Undated", releaseDate = null)
        val metadata = undated.copy(sourceId = "org.openlibrary.metadata", releaseDate = "2026-11-01")
        val future = recent.copy(id = "future", title = "Future", releaseDate = "2026-12-01")
        val month = recent.copy(id = "month", title = "Month", releaseDate = "2026-11")
        val old = recent.copy(id = "old", title = "Old", releaseDate = "2025-11-01")
        val foreign = recent.copy(id = "foreign", title = "Foreign", sourceUrl = "https://www.audible.co.uk/pd/foreign")
        val shelves = forYouReasonShelves(listOf(recent, undated, metadata, future, month, old, foreign), emptyList(), listOf(Follow("author", anchor.author)), emptyList(), today)
        assertEquals(listOf("Another adventure"), shelves.single().rows.map { it.group.book.title })
        assertEquals("New from Audible", shelves.single().title)
    }

    @Test fun dislikedFinishedSeedIsSkippedForNextEligibleFinishedWork() {
        val disliked = Book(title = "Recent disliked", author = "Other Author", finished = true, lastPlayedAt = 200)
        val earlier = Book(title = anchor.title, author = anchor.author, finished = true, lastPlayedAt = 100)
        val shelf = forYouReasonShelves(listOf(next), listOf(disliked, earlier), emptyList(),
            listOf(Taste(disliked.discoveryBook(), "disliked")), today).single()
        assertEquals("Because you finished ${anchor.title}", shelf.title)
    }

    @Test fun audibleReasonNamesActualInputWithoutRepeatingDateOrLibraryStatus() {
        val recent = next.copy(releaseDate = "2026-11-01", sourceUrl = "https://www.audible.com/pd/next")
        val row = forYouReasonShelves(listOf(recent), emptyList(), listOf(Follow("author", anchor.author)), emptyList(), today)
            .single().rows.single()
        assertEquals("You follow ${anchor.author}", row.reason)
        assertEquals("", row.status)
        assertEquals("2026-11-01", row.group.book.releaseDate)
        assertEquals("Adventures is in your library", audibleRelevance(recent.copy(series = "Adventures #2"),
            listOf(Book(title = "First", author = anchor.author, series = "Adventures #1")), emptyList()))
    }

    @Test fun inlineReleaseChoosesNearestUnhiddenUnconfirmedScheduledRecording() {
        fun entry(id: String, date: String, available: Boolean = false) = ReleaseEntry(id, id, next, "us", date, releasePrecision(date), "Following author", true, 1, available)
        val state = ReleaseState(entries = listOf(entry("later", "2026-12-01"), entry("hidden", "2026-11-09"),
            entry("available", "2026-11-09", true), entry("past", "2026-11-08"), entry("next", "2026-11-10")), hidden = setOf("hidden"))
        assertEquals("next", nextInlineRelease(state, today)?.key)
    }
}
