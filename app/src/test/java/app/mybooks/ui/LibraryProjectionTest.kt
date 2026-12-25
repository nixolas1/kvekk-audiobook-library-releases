package app.mybooks.ui

import app.mybooks.data.Book
import app.mybooks.data.LibrarySort
import app.mybooks.data.READ_STATUS_ADDED_AT
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LibraryProjectionTest {
    @Test fun continueDestinationIncludesAllPlayableProgressIncludingUndatedImports() = runBlocking {
        val progress = Book(id = "legacy", title = "Imported progress", positionMs = 42,
            tracks = listOf(app.mybooks.data.AudioTrack("file:///book.mp3", "One", 1000)))
        val latest = progress.copy(id = "latest", lastPlayedAt = 100)
        val books = listOf(progress, latest, progress.copy(id = "finished", finished = true),
            progress.copy(id = "not-started", positionMs = 0, lastPlayedAt = 200),
            progress.copy(id = "saved", tracks = emptyList()), progress.copy(id = "hidden", sourceId = "hidden"))
        val request = LibraryProjectionRequest(books, setOf("hidden"), "All", LibrarySort.RECENT,
            "", emptyMap(), false, continueOnly = true)
        val result = projectLibrary(request)
        assertEquals(listOf("latest", "legacy"), result.shown.map { it.id })
        assertSame(progress, result.shown.last())
        assertTrue(result.shelves.isEmpty())
    }

    @Test fun homeProjectionUsesCuratedOrderingWithoutDroppingReadStatusRows() = runBlocking {
        val recent = Book(id = "recent", title = "Recent", positionMs = 4, lastPlayedAt = 10,
            tracks = listOf(app.mybooks.data.AudioTrack("file:///recent.mp3", "One", 1000)))
        val added = Book(id = "added", title = "Added", addedAt = 20)
        val result = projectLibrary(LibraryProjectionRequest(listOf(added, recent), emptySet(), "All",
            LibrarySort.HOME, "", emptyMap(), false))
        assertEquals(listOf("recent", "added"), result.shown.map { it.id })
    }

    private fun request(books: List<Book>, query: String = "", seriesView: Boolean = true) =
        LibraryProjectionRequest(books, setOf("hidden"), "All", LibrarySort.ADDED, query, emptyMap(), seriesView)

    @Test fun concurrentQueriesKeepTheirOwnSnapshotIdentityAndExactRecordingObjects() = runBlocking {
        val books = (0 until 2_000).map { index ->
            Book(id = "$index", title = if (index % 2 == 0) "Alpha" else "Beta", author = "Author",
                series = "Saga #${2_000 - index}", sourceId = if (index % 5 == 0) "hidden" else "visible",
                addedAt = index.toLong())
        }
        val alpha = request(books, "alpha")
        val beta = request(books, "beta")
        val first = async { projectLibrary(alpha) }
        val second = async { projectLibrary(beta) }
        val betaResult = second.await()
        val alphaResult = first.await()
        assertSame(alpha, alphaResult.request)
        assertSame(beta, betaResult.request)
        assertTrue(alphaResult.shown.all { it.title == "Alpha" && it.sourceId == "visible" })
        assertTrue(betaResult.shown.all { it.title == "Beta" && it.sourceId == "visible" })
        assertEquals(books.filter { it.title == "Beta" && it.sourceId == "visible" }.map { it.id }.toSet(),
            betaResult.shown.map { it.id }.toSet())
        betaResult.shown.forEach { assertSame(books[it.id.toInt()], it) }
        assertEquals(betaResult.shown, betaResult.shelves.single().books)
        assertEquals(2_000, betaResult.sourceChoices.sumOf { it.count })
        assertEquals(books, betaResult.seriesBooks.values.single())
    }

    @Test fun changedBookSnapshotAndListModeReturnCurrentStatusWithoutShelves() = runBlocking {
        val original = Book(id = "one", title = "One", author = "A", series = "Saga #1")
        val first = projectLibrary(request(listOf(original)))
        val current = original.copy(finished = true, positionMs = 42)
        val nextRequest = LibraryProjectionRequest(listOf(current), emptySet(), "Finished", LibrarySort.ADDED,
            "", emptyMap(), false)
        val next = projectLibrary(nextRequest)
        assertSame(original, first.shown.single())
        assertSame(current, next.shown.single())
        assertSame(nextRequest, next.request)
        assertTrue(next.shelves.isEmpty())
    }

    @Test fun filteredSeriesActionsIncludeMatchingHiddenCreditsButExcludeOtherAuthors() = runBlocking {
        val eight = Book(id = "eight", title = "Eight", author = "Rick Scar", sourceId = "visible",
            series = "Player Reached the Top Series #8", positionMs = 800)
        val eleven = Book(id = "eleven", title = "Eleven", sourceId = "hidden",
            author = "Rick Scar, Dark Matter - translator, Valeria Kornosenko - introduction by",
            series = "Player Reached the Top Series #11", finished = true, positionMs = 1100)
        val unrelated = eight.copy(id = "other", author = "Other Writer")
        val coauthored = eight.copy(id = "coauthored", author = "Rick Scar, Other Writer")
        val unknown = eight.copy(id = "unknown", author = "Unknown author")
        val result = projectLibrary(request(listOf(eight, eleven, unrelated, coauthored, unknown), "Eight"))
        val shelf = result.shelves.single { it.books == listOf(eight) }
        assertEquals(listOf(eight, eleven), result.seriesBooks[shelf.key])
        assertSame(eight, result.seriesBooks[shelf.key]!![0])
        assertSame(eleven, result.seriesBooks[shelf.key]!![1])
        assertFalse(result.shown.contains(eleven))
        assertEquals(4, result.shelves.size)
    }
    @Test fun notStartedIncludesSavedAndImportedBooksButExcludesAnyListeningOrCompletion() = runBlocking {
        val saved = Book(id = "saved", title = "Saved")
        val imported = saved.copy(id = "imported", tracks = listOf(app.mybooks.data.AudioTrack("file:///book.mp3", "One", 1000)))
        val books = listOf(saved, imported, saved.copy(id = "played", lastPlayedAt = 10),
            saved.copy(id = "position", positionMs = 1), saved.copy(id = "chapter", trackIndex = 1),
            saved.copy(id = "finished", finished = true))
        val request = LibraryProjectionRequest(books, emptySet(), "Not started", LibrarySort.ADDED,
            "", emptyMap(), false)
        assertEquals(setOf("saved", "imported"), projectLibrary(request).shown.map { it.id }.toSet())
        assertEquals(books, request.books)
    }

    @Test fun readStatusesRemainFinishedButDoNotAppearAsSavedForLater() = runBlocking {
        val read = Book(id = "read", title = "A", finished = true, addedAt = READ_STATUS_ADDED_AT)
        val saved = Book(id = "saved", title = "Z", addedAt = 10)
        fun filtered(filter: String) = LibraryProjectionRequest(listOf(read, saved), emptySet(), filter,
            LibrarySort.ADDED, "", emptyMap(), false)
        assertEquals(listOf("saved"), projectLibrary(filtered("Saved")).shown.map { it.id })
        assertEquals(listOf("read"), projectLibrary(filtered("Finished")).shown.map { it.id })
        assertEquals(listOf("saved", "read"), projectLibrary(filtered("All")).shown.map { it.id })
    }

}
