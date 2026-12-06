package app.mybooks.ui

import app.mybooks.data.Book
import app.mybooks.data.AudioTrack
import app.mybooks.data.LibrarySort
import app.mybooks.data.READ_STATUS_ADDED_AT
import app.mybooks.data.sortedLibrary
import app.mybooks.sources.SearchRanking
import kotlin.system.measureNanoTime
import org.junit.Assert.*
import org.junit.Test

class LibraryShelvesTest {
    @Test fun readOnlyVolumesHaveBottomShelfWithoutChangingSavedSeriesReadingOrder() {
        val saved = Book(id = "saved", title = "Second", author = "A", series = "Saga #2")
        val read = saved.copy(id = "read", title = "First", series = "Saga #1", finished = true, addedAt = READ_STATUS_ADDED_AT)
        val shelves = libraryShelves(listOf(read, saved))
        assertEquals(listOf(saved), shelves.first().books)
        assertEquals("Previously read", shelves.last().title)
        assertEquals(listOf(read), shelves.last().books)
        assertFalse(shelves.last().isSeries)
    }

    @Test fun deleteFilesReviewsLocalOriginalsDownloadsAndMixedBooks() {
        val imported = AudioTrack("content://documents/imported.m4b", "Imported")
        val downloaded = AudioTrack("file:///private/download.m4b", "Downloaded", managed = true)
        assertTrue(libraryHasDeletableFiles(Book(title = "Imported", tracks = listOf(imported))))
        assertFalse(libraryHasDeletableFiles(Book(title = "Remote", tracks = listOf(downloaded.copy(uri = "https://server/audio")))))
        assertFalse(libraryHasDeletableFiles(Book(title = "Missing", tracks = listOf(downloaded.copy(uri = "missing:download")))))
        assertTrue(libraryHasDeletableFiles(Book(title = "Downloaded", tracks = listOf(downloaded))))
        assertTrue(libraryHasDeletableFiles(Book(title = "Mixed", tracks = listOf(imported, downloaded))))
        val protectedTrack = AudioTrack("aaxc://package", "Protected", offlinePackage = true)
        assertFalse(libraryHasDeletableFiles(Book(title = "Unlinked package", tracks = listOf(protectedTrack))))
        assertTrue(libraryHasDeletableFiles(Book(title = "Linked package", tracks = listOf(protectedTrack), acquisitionId = "download-id")))
        assertEquals("Delete files", LibraryAction.DELETE_FILES.label(false))
    }

    @Test fun seriesAreNumericallyOrderedAndStandaloneBooksRemainVisible() {
        val books = listOf(Book(title = "Ten", author = "A", series = "Saga #10"), Book(title = "Solo"),
            Book(title = "Two", author = "A", series = "Saga #2"), Book(title = "One", author = "A", series = "Saga #1"))
        val shelves = libraryShelves(books)
        assertEquals(listOf("One", "Two", "Ten"), shelves.first().books.map { it.title })
        assertEquals("Solo", shelves.last().books.single().title)
        assertEquals("Standalones", shelves.last().title)
        assertFalse(shelves.last().isSeries)
    }
    @Test fun seriesCardTitlesKeepTheDistinguishingTitleAndNumber() {
        listOf(
            Triple("Unintended Cultivator: Volume 9", "Unintended Cultivator", 9.0) to "Volume 9",
            Triple("Unintended Cultivator, Volume 8", "Unintended Cultivator", 8.0) to "Volume 8",
            Triple("Mechanized Book 1 - Starry-Eyed", "Mechanized", 1.0) to "Book 1: Starry-Eyed",
            Triple("Beware of Chicken 6: A Xianxia Cultivation Novel", "Beware of Chicken", 6.0) to "Book 6: A Xianxia Cultivation Novel",
            Triple("Beware of Chicken 6: A Xianxia Cultivation Novel: Beware of Chicken, Book 6", "Beware of Chicken", 6.0) to "Book 6: A Xianxia Cultivation Novel",
            Triple("Cradle: Unsouled (Cradle #1)", "Cradle", 1.0) to "Book 1: Unsouled",
            Triple("Through Adversity: Worth the Candle, Book 1", "Worth the Candle", 1.0) to "Book 1: Through Adversity",
            Triple("Dune", "Dune Chronicles", 1.0) to "Dune",
            Triple("Saga", "Saga", 3.0) to "Book 3",
        ).forEach { (input, expected) ->
            assertEquals(input.first, expected, librarySeriesCardTitle(input.first, input.second, input.third))
        }
    }
    @Test fun seriesCardTitlesIgnoreCasePunctuationAndWhitespaceAtWordBoundaries() {
        assertEquals("Volume 9", librarySeriesCardTitle("  UNINTENDED—Cultivator (Volume 9) ", "Unintended   Cultivator", 9.0))
        assertEquals("Book 2: The Return", librarySeriesCardTitle("The Return (SAGA)", "Saga", 2.0))
        assertEquals("Book 6: Subtitle", librarySeriesCardTitle("Saga #6 — Subtitle", "Saga", 6.0))
        assertEquals("Sagas: Volume 1", librarySeriesCardTitle("Sagas: Volume 1", "Saga", 1.0))
        assertEquals("Saga", librarySeriesCardTitle("Saga", "", 1.0))
    }
    @Test fun seriesCardTitlesRemoveRepeatedNamesAndOnlyMatchingPositionMarkers() {
        listOf("6", "#6", "Book 6", "Bk 6", "Vol 6", "Vol. 6", "Volume 6", "Part 6", "bOoK 6").forEach { marker ->
            val title = "Saga: $marker: The Return [SAGA, $marker]"
            assertEquals(marker, "Book 6: The Return", librarySeriesCardTitle(title, "Saga", 6.0))
            assertEquals(marker, "The Return", librarySeriesCardTitle(title, "Saga", null))
            assertEquals(marker, marker, librarySeriesCardTitle("Saga: $marker, Book 6", "Saga", 6.0))
        }
        assertEquals("Book 2: Part 1: The Return", librarySeriesCardTitle("Saga: Part 1: The Return, Book 2", "Saga", 2.0))
        assertEquals("Book 2.5: Interlude", librarySeriesCardTitle("Saga #2.5: Interlude (Saga, Vol. 2.5)", "Saga", 2.5))
        assertEquals("Book 6: The Return", librarySeriesCardTitle("Saga: Book 6 - The Return – Saga — Part 6", "Saga", 6.0))
        assertEquals("Book 6: The Return", librarySeriesCardTitle("SAGA—NAME 6: The Return [Saga Name, Book 6]", "Saga Name", 6.0))
        assertEquals("Book 3", librarySeriesCardTitle("Saga: (SAGA)", "Saga", 3.0))
        assertEquals("Saga: (SAGA)", librarySeriesCardTitle("Saga: (SAGA)", "Saga", null))
    }
    @Test fun seriesCardTitlesPreserveUnknownPositionsAndFractionalNumbers() {
        assertEquals("Saga", librarySeriesCardTitle("Saga", "Saga", null))
        assertEquals("The Return", librarySeriesCardTitle("Saga: The Return", "Saga", null))
        assertEquals("Book 2.5", librarySeriesCardTitle("Saga", "Saga", 2.5))
        assertEquals("Volume 2.5", librarySeriesCardTitle("Saga: Volume 2.5", "Saga", 2.5))
        assertEquals("Book 2.5: Interlude", librarySeriesCardTitle("Saga: Interlude", "Saga", 2.5))
        assertEquals("Book 1: Volume 11", librarySeriesCardTitle("Saga: Volume 11", "Saga", 1.0))
        assertEquals("Book 2: Volume 2.5", librarySeriesCardTitle("Saga: Volume 2.5", "Saga", 2.0))
    }
    @Test fun unrelatedAuthorsCannotShareSeriesRemovalScope() {
        val a = Book(title = "First", author = "Alice", series = "The Journey #1")
        val b = Book(title = "First", author = "Bob", series = "The Journey #1")
        assertNotEquals(librarySeriesKey(a), librarySeriesKey(b))
        assertEquals(2, libraryShelves(listOf(a, b)).size)
        assertEquals(librarySeriesKey(a), librarySeriesKey(a.copy(series = "The Journey #2")))
    }
    @Test fun missingAuthorDoesNotAuthorizeBulkGrouping() {
        val a = Book(title = "One", series = "Chronicles #1")
        val b = Book(title = "Two", series = "Chronicles #2")
        assertNotEquals(librarySeriesKey(a), librarySeriesKey(b))
        assertNotEquals(librarySeriesKey(a.copy(author = "")), librarySeriesKey(b.copy(author = "")))
    }
    @Test fun existingCrossSourceBooksGroupWithoutChangingRecordsOrProgress() {
        val eight = Book(id = "eight", title = "Book Eight", author = "Rick Scar", sourceId = "abb",
            series = "Player Reached the Top Series #8", positionMs = 1234, lastPlayedAt = 50)
        val nine = Book(id = "nine", title = "Book Nine", author = "Rick Scar, Dark Matter - translator", sourceId = "audible",
            series = "Player Reached the Top Series #9", finished = true)
        val eleven = Book(id = "eleven", title = "Book Eleven", sourceId = "audible",
            author = "Rick Scar, Dark Matter - translator, Valeria Kornosenko - introduction by",
            series = "Player Reached the Top Series #11", positionMs = 9000)
        val shelf = libraryShelves(listOf(eleven, nine, eight)).single()
        assertEquals("Player Reached the Top Series", shelf.title)
        assertEquals(listOf(eight, nine, eleven), shelf.books)
        assertSame(eight, shelf.books[0])
        assertSame(nine, shelf.books[1])
        assertSame(eleven, shelf.books[2])
    }
    @Test fun explicitContributorRolesAreIgnoredBeforeNormalizingPunctuation() {
        val plain = Book(title = "One", author = "Rick Scar", series = "Saga #1")
        listOf(
            "RICK SCAR; Dark Matter – Translator; Valeria Kornosenko — Introduction by",
            "Rick Scar (author), Dark Matter [translator], Valeria Kornosenko (introduction by)",
            "Rick Scar: author, Dark Matter: translated by, Reader: narrator",
            "Rick Scar, Someone - foreword by, Someone Else - afterword by",
            "Rick Scar, Valeria Kornosenko - introduction and notes by, Dark Matter - translator.",
        ).forEach { credits ->
            assertEquals(credits, librarySeriesKey(plain), librarySeriesKey(plain.copy(author = credits)))
        }
        val initials = plain.copy(author = "R. Scar")
        assertEquals(librarySeriesKey(initials), librarySeriesKey(initials.copy(author = "R Scar, Reader - narrator")))
    }
    @Test fun coauthorSetsMustMatchCompletelyRegardlessOfCreditOrder() {
        val duo = Book(title = "One", author = "Rick Scar & Alice Writer", series = "Saga #1")
        assertEquals(librarySeriesKey(duo), librarySeriesKey(duo.copy(
            author = "Alice Writer, Rick Scar, Reader - narrator")))
        listOf("Rick Scar", "Rick Scar, Bob Writer", "Alice Writer", "Rick Scar, Dark Matter").forEach { author ->
            assertNotEquals(author, librarySeriesKey(duo), librarySeriesKey(duo.copy(author = author)))
        }
        // A role word in a person's name is not an explicitly marked credit.
        assertNotEquals(librarySeriesKey(duo.copy(author = "Rick Scar")),
            librarySeriesKey(duo.copy(author = "Rick Scar, The Translator")))
        assertNotEquals(librarySeriesKey(duo.copy(author = "Rick Scar")),
            librarySeriesKey(duo.copy(author = "Rick Scar, Reader - narrator of worlds")))
    }
    @Test fun contributorOnlyAndPartlyUnknownCreditsCannotAuthorizeBulkGrouping() {
        val a = Book(title = "One", series = "Saga #1")
        val b = Book(title = "Two", series = "Saga #2")
        listOf("Reader - narrator", "Unknown author, Reader - narrator", "Rick Scar, Unknown author").forEach { author ->
            assertNotEquals(author, librarySeriesKey(a.copy(author = author)), librarySeriesKey(b.copy(author = author)))
        }
    }
    @Test fun existingSupportedSeriesFormatsShareAnIdentityButDifferentTitlesDoNot() {
        val a = Book(title = "One", author = "Rick Scar", series = "Player Reached the Top Series #8")
        listOf("Player Reached the Top Series, Book 9", "Player Reached the Top Series Volume 11").forEach { series ->
            assertEquals(series, librarySeriesKey(a), librarySeriesKey(a.copy(series = series)))
        }
        assertNotEquals(librarySeriesKey(a), librarySeriesKey(a.copy(series = "Player Reached the Top #8")))
        assertNotEquals(librarySeriesKey(a), librarySeriesKey(a.copy(author = "Other Writer, Reader - narrator")))
    }
    @Test fun unknownNumbersSortAfterKnownAndShelvesPreserveInputOrder() {
        val first = Book(title = "B", author = "A", series = "Other #3")
        val unknown = Book(title = "Companion", author = "A", series = "Saga")
        val numbered = Book(title = "One", author = "A", series = "Saga #1")
        val shelves = libraryShelves(listOf(first, unknown, numbered))
        assertEquals("Other", shelves.first().title)
        assertEquals(listOf("One", "Companion"), shelves.last().books.map { it.title })
    }
    @Test fun seriesFocusPrefersLatestPlayedUnfinishedThenFirstUnfinished() {
        val one = Book(title = "One", finished = true, lastPlayedAt = 900)
        val two = Book(title = "Two", lastPlayedAt = 100)
        val three = Book(title = "Three", lastPlayedAt = 500)
        val four = Book(title = "Four")
        assertEquals(2, librarySeriesFocusIndex(listOf(one, two, three, four)))
        assertEquals(1, librarySeriesFocusIndex(listOf(one, two.copy(lastPlayedAt = 0), four)))
        assertEquals(0, librarySeriesFocusIndex(listOf(one, one)))
    }
    @Test fun largeLibraryProjectionPreservesFilteredIdentityAndReadingOrder() {
        // Several recordings per series, with authors deliberately sharing series names.
        val books = (0 until 5_000).map { index ->
            Book(id = "book-$index", title = "Book ${index % 20}", author = "Author ${index / 100}",
                series = if (index % 10 == 0) null else "Saga ${index / 200} #${20 - index % 20}",
                sourceId = if (index % 2 == 0) "hidden" else "visible", addedAt = index.toLong())
        }
        val shown = sortedLibrary(visibleLibrarySources(books, setOf("hidden")), LibrarySort.ADDED, "saga")
        lateinit var shelves: List<LibraryShelf>
        val elapsed = measureNanoTime { shelves = libraryShelves(shown) }
        assertEquals(shown.map { it.id }.toSet(), shelves.flatMap { it.books }.map { it.id }.toSet())
        assertEquals(shown.size, shelves.sumOf { it.books.size })
        assertEquals(shown.map { librarySeriesKey(it) ?: "standalone" }.distinct(), shelves.map { it.key })
        shelves.forEach { shelf ->
            assertTrue(shelf.books.all { it.sourceId == "visible" })
            val expected = shown.filter { librarySeriesKey(it) == shelf.key }.sortedWith(
                compareBy<Book> { SearchRanking.seriesPosition(it.series) ?: Double.MAX_VALUE }.thenBy { it.title })
            assertEquals(expected, shelf.books)
        }
        // Diagnostic only: machine timings are evidence, never a flaky correctness threshold.
        println("LibraryShelvesTest: 5000 input books, ${shown.size} visible, ${shelves.size} shelves, projection ${elapsed / 1_000_000.0} ms")
    }

}
