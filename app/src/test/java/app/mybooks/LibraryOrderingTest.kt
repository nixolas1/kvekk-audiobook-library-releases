package app.mybooks

import app.mybooks.data.*
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.PublicShelfBook
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryOrderingTest {
    private fun ids(books: List<Book>, sort: LibrarySort, query: String = "") = sortedLibrary(books, sort, query).map { it.id }

    @Test fun durationIsShortestFirstWithUnknownLastAndStableTies() {
        val books = listOf(Book(id = "z", title = "Same", durationMs = 0), Book(id = "b", title = "Same", durationMs = 5), Book(id = "a", title = "Same", durationMs = 5),
            Book(id = "s", title = "Short", durationMs = 1), Book(id = "n", title = "Another unknown"))
        assertEquals(listOf("s", "a", "b", "n", "z"), ids(books, LibrarySort.DURATION))
        assertEquals(ids(books, LibrarySort.DURATION), ids(books.reversed(), LibrarySort.DURATION))
    }

    @Test fun sizeIsLargestFirstUnknownLast() {
        val books = listOf(Book(id = "u", title = "A"), Book(id = "s", title = "B", sizeBytes = 10), Book(id = "l", title = "C", sizeBytes = 99))
        assertEquals(listOf("l", "s", "u"), ids(books, LibrarySort.SIZE))
    }

    @Test fun releaseDateIsNewestFirstAndInvalidDatesAreUnknown() {
        val books = listOf(Book(id = "old", title = "A", releaseDate = "2001-02-03"), Book(id = "bad", title = "B", releaseDate = "2024-13-40"),
            Book(id = "new", title = "C", releaseDate = "2024-05-01"), Book(id = "none", title = "D"))
        assertEquals(listOf("new", "old", "bad", "none"), ids(books, LibrarySort.RELEASE_DATE))
    }

    @Test fun titleAndAuthorAreAlphabeticIgnoringCaseWithUnknownAuthorLast() {
        val books = listOf(Book(id = "1", title = "beta", author = "Zed"), Book(id = "2", title = "Alpha", author = "Unknown author"),
            Book(id = "3", title = "Gamma", author = "adams"), Book(id = "4", title = "Delta", author = ""))
        assertEquals(listOf("2", "1", "4", "3"), ids(books, LibrarySort.TITLE))
        assertEquals(listOf("3", "1", "2", "4"), ids(books, LibrarySort.AUTHOR))
    }

    @Test fun recentAndAddedAreNewestFirst() {
        val books = listOf(Book(id = "a", title = "A", addedAt = 1, lastPlayedAt = 0), Book(id = "b", title = "B", addedAt = 2, lastPlayedAt = 0), Book(id = "c", title = "C", addedAt = 0, lastPlayedAt = 9))
        assertEquals(listOf("c"), ids(books, LibrarySort.RECENT))
        assertEquals(listOf("b", "a", "c"), ids(books, LibrarySort.ADDED))
    }

    @Test fun publicShelfImportsDoNotAppearRecentlyPlayedEvenWhenRead() {
        val imports = planPublicShelfImport(emptyList(), listOf(
            PublicShelfBook(CatalogBook("goodreads", "unread", "Unread import", "Author"), setOf("to-read")),
            PublicShelfBook(CatalogBook("goodreads", "read", "Read import", "Author"), setOf("read")),
        )).additions
        val older = Book(id = "older", title = "Older listen", lastPlayedAt = 10, addedAt = 100)
        val latest = Book(id = "latest", title = "Latest listen", lastPlayedAt = 20, addedAt = 1)
        val books = imports + older + latest

        assertEquals(listOf("latest", "older"), ids(books, LibrarySort.RECENT))
        assertEquals(imports.map { it.id }.toSet(), ids(books, LibrarySort.ADDED).take(2).toSet())
        assertEquals(emptyList<String>(), ids(books, LibrarySort.RECENT, "import"))
        assertEquals(listOf("latest"), ids(books, LibrarySort.RECENT, "latest"))
        assertEquals(0L, imports.last().lastPlayedAt)
        assertEquals(true, imports.last().finished)
    }

    @Test fun undatedProgressDoesNotInventRecencyOrGetDiscarded() {
        val legacy = Book(id = "legacy", title = "Undated progress", positionMs = 500, trackIndex = 1)
        assertEquals(emptyList<String>(), ids(listOf(legacy), LibrarySort.RECENT))
        assertEquals(listOf("legacy"), ids(listOf(legacy), LibrarySort.ADDED))
        assertEquals(500L, legacy.positionMs)
        assertEquals(1, legacy.trackIndex)
    }

    @Test fun searchCoversTitleAuthorSeriesNarratorAndAllTermsMustMatch() {
        val books = listOf(Book(id = "t", title = "Unsouled", author = "Will Wight", series = "Cradle #1", narrator = "Travis Baldree"), Book(id = "o", title = "Other", author = "Someone"))
        assertEquals(listOf("t"), ids(books, LibrarySort.TITLE, "unsouled"))
        assertEquals(listOf("t"), ids(books, LibrarySort.TITLE, "WIGHT"))
        assertEquals(listOf("t"), ids(books, LibrarySort.TITLE, "cradle"))
        assertEquals(listOf("t"), ids(books, LibrarySort.TITLE, "baldrée will"))
        assertEquals(emptyList<String>(), ids(books, LibrarySort.TITLE, "cradle someone"))
        assertEquals(2, ids(books, LibrarySort.TITLE, "  ").size)
    }
    @Test fun legacySavedNamesKeepTheirOrderingAndDirectionsCanReverse() {
        val oldNames = listOf("RECENT", "ADDED", "TITLE", "AUTHOR", "RELEASE_DATE", "DURATION", "SIZE")
        oldNames.forEach { name -> assertEquals(name, librarySortFromSaved(name).name) }
        assertEquals(LibrarySort.ADDED, librarySortFromSaved("unknown"))
        val books = listOf(Book(id = "a", title = "A", narrator = "Zed", durationMs = 10),
            Book(id = "b", title = "B", narrator = "Amy", durationMs = 20), Book(id = "u", title = "Unknown"))
        assertEquals(listOf("b", "a", "u"), sortedLibrary(books, LibrarySort.DURATION, "", descending = true).map { it.id })
        assertEquals(listOf("b", "a", "u"), sortedLibrary(books, LibrarySort.NARRATOR, "").map { it.id })
        assertEquals(listOf("a", "b", "u"), sortedLibrary(books, LibrarySort.NARRATOR, "", descending = true).map { it.id })
    }
    @Test fun homeSavedNameRoundTripsAndOrdersProgressBeforeRecentAdditions() {
        assertEquals(LibrarySort.HOME, librarySortFromSaved("HOME"))
        assertEquals(LibrarySort.ADDED, librarySortFromSaved(null))
        val books = listOf(Book(id = "new", title = "New", addedAt = 20),
            Book(id = "playing", title = "Playing", addedAt = 1, positionMs = 1, lastPlayedAt = 5),
            Book(id = "old", title = "Old", addedAt = 2))
        assertEquals(listOf("playing", "new", "old"), ids(books, LibrarySort.HOME))
    }
    @Test fun continueListeningKeepsCurrentBookAndPlacesItFirst() {
        val current = Book(id = "current", title = "Current", positionMs = 10, lastPlayedAt = 1,
            tracks = listOf(AudioTrack("file:///current.mp3", "One", 1000)))
        val other = current.copy(id = "other", lastPlayedAt = 20)
        assertEquals(listOf("current", "other"), app.mybooks.ui.continueListening(listOf(other, current), "current").map { it.id })
        assertEquals(listOf("current"), app.mybooks.ui.continueListening(listOf(current), "current").map { it.id })
    }
    @Test fun catalogReadStatusesStayAfterRealAdditionsInEverySortAndDirection() {
        val status = Book(id = "status", title = "A", author = "A", finished = true,
            addedAt = READ_STATUS_ADDED_AT, durationMs = 100, sizeBytes = 100, releaseDate = "2030-01-01")
        val saved = Book(id = "saved", title = "Z", author = "Z", addedAt = 10)
        LibrarySort.entries.filter { it != LibrarySort.RECENT }.forEach { sort ->
            listOf(false, true).forEach { direction ->
                assertEquals(listOf("saved", "status"), sortedLibrary(listOf(status, saved), sort, "", direction).map { it.id })
            }
        }
        assertEquals(emptyList<Book>(), sortedLibrary(listOf(status), LibrarySort.RECENT, ""))
    }

    @Test fun addedTiesPreferPlayableBooksAndTreatZeroAsUnknown() {
        val saved = Book(id = "saved", title = "A title", addedAt = 10)
        val playable = Book(id = "playable", title = "Z title", addedAt = 10, tracks = listOf(AudioTrack("file:///book.m4b", "book")))
        val undated = Book(id = "undated", title = "B title", addedAt = 0)
        assertEquals(listOf("playable", "saved", "undated"), ids(listOf(undated, saved, playable), LibrarySort.ADDED))
        assertEquals(listOf("playable", "saved", "undated"),
            sortedLibrary(listOf(undated, saved, playable), LibrarySort.ADDED, "", descending = false).map { it.id })
    }

    @Test fun recentTiesFollowTheChosenDirectionAndKeepReadStatusesLast() {
        val older = Book(id = "older", title = "A", addedAt = 1, lastPlayedAt = 100)
        val newer = Book(id = "newer", title = "B", addedAt = 2, lastPlayedAt = 100)
        val undated = Book(id = "undated", title = "C", addedAt = 0, lastPlayedAt = 100)
        val status = Book(id = "status", title = "D", addedAt = READ_STATUS_ADDED_AT, lastPlayedAt = 100, finished = true)
        val books = listOf(status, undated, newer, older)
        assertEquals(listOf("newer", "older", "undated", "status"), ids(books, LibrarySort.RECENT))
        assertEquals(listOf("older", "newer", "undated", "status"),
            sortedLibrary(books, LibrarySort.RECENT, "", descending = false).map { it.id })
    }

}
