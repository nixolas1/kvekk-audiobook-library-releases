package app.mybooks.ui

import app.mybooks.data.*
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.ReleaseDatePrecision
import app.mybooks.sources.ReleaseEntry
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryHomeSectionTest {
    private fun playable(id: String, title: String = id, series: String? = null, added: Long = 1, position: Long = 0,
        finished: Boolean = false, played: Long = 0) = Book(id = id, title = title, author = "Author", series = series,
        addedAt = added, positionMs = position, finished = finished, lastPlayedAt = played,
        tracks = listOf(AudioTrack("file:///$id.mp3", "Audio", 10_000)))

    private fun release(id: String, date: String, work: String = id, available: Boolean = false) = ReleaseEntry(
        key = id, workKey = work, book = CatalogBook("audible", id, id, "Author", coverUrl = null), region = "us",
        date = date, precision = ReleaseDatePrecision.DAY, reason = "Followed", explicitFollow = true, checkedAt = 1,
        available = available)

    @Test fun buildsContinueRecentNextUpAndRecentReleaseSectionsWithoutCrossSectionDuplicates() {
        val first = playable("first", "Saga One", "Saga #1", added = 5, position = 100, finished = true)
        val second = playable("second", "Saga Two", "Saga #2", added = 10)
        val active = playable("active", "Current", position = 400, played = 20)
        val saved = playable("saved", "Saved", added = 30)
        val status = Book(id = "status", title = "Read marker", addedAt = READ_STATUS_ADDED_AT, finished = true)
        val list = LibraryList(id = "up-next", name = "uP nExT")
        val entries = listOf(release("boundary", "2024-05-01", "same"), release("duplicate", "2024-04-30", "same"),
            release("outside", "2024-04-30"))
        val home = buildLibraryHome(listOf(first, second, active, saved, status), "active", listOf(list),
            listOf(LibraryListMembership(list.id, "second")), entries, LocalDate.parse("2024-05-31"))

        assertEquals(listOf("active"), home.continueListening.map { it.id })
        assertEquals(listOf("saved", "second", "first", "active"), home.recentAdditions.map { it.id })
        assertEquals(listOf("second", "saved"), home.nextUp.map { it.id })
        assertEquals("Next in Saga", home.nextUpReasons["second"])
        assertEquals("Start listening", home.nextUpReasons["saved"])
        assertEquals(listOf("boundary"), home.recentlyReleased.map { it.key })
        assertTrue(home.nextUp.none { it.id in home.continueListening.map(Book::id) })
    }

    @Test fun releaseWindowIncludesTodayAndThirtyDaysButExcludesOlderAndFuture() {
        val today = LocalDate.parse("2025-06-30")
        val releases = listOf(release("today", "2025-06-30", available = true), release("unconfirmed-today", "2025-06-30", available = false),
            release("edge", "2025-05-31"), release("old", "2025-05-30"), release("future", "2025-07-01"))
        assertEquals(listOf("today", "edge"), buildLibraryHome(emptyList(), null, emptyList(), emptyList(), releases, today).recentlyReleased.map { it.key })
    }

    @Test fun emptyLibraryProducesNoSections() {
        val home = buildLibraryHome(emptyList(), null, emptyList(), emptyList(), today = LocalDate.parse("2025-01-01"))
        assertTrue(home.continueListening.isEmpty())
        assertTrue(home.recentAdditions.isEmpty())
        assertTrue(home.nextUp.isEmpty())
        assertTrue(home.recentlyReleased.isEmpty())
    }

    @Test fun headerCountExcludesReadStatusRowsOutsideFinished() {
        val read = playable("read")
        val saved = playable("saved")
        val finished = playable("finished", finished = true)
        val status = Book(id = "status", title = "Read marker", addedAt = READ_STATUS_ADDED_AT, finished = true)
        val books = listOf(read, saved, finished, status)
        assertEquals("3 books", libraryHeaderCountLabel(books, books, "All"))
        assertEquals("2 of 3 books", libraryHeaderCountLabel(books, listOf(read, saved), "All"))
        // A read-status row leaking into a non-Finished shelf must not inflate the visible count.
        assertEquals("1 of 3 books", libraryHeaderCountLabel(books, listOf(saved, status), "Saved"))
        assertEquals("4 books", libraryHeaderCountLabel(books, books, "Finished"))
        assertEquals("2 of 4 books", libraryHeaderCountLabel(books, listOf(finished, status), "Finished"))
        assertEquals("1 book", libraryHeaderCountLabel(listOf(read), listOf(read), "All"))
        assertEquals("1 book", libraryHeaderCountLabel(listOf(status), listOf(status), "Finished"))
        assertEquals("0 books", libraryHeaderCountLabel(listOf(status), emptyList(), "All"))
    }
}
