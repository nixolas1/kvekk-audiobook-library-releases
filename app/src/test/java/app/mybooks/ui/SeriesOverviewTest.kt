package app.mybooks.ui

import app.mybooks.data.*
import app.mybooks.sources.*
import org.junit.Assert.*
import org.junit.Test

class SeriesOverviewTest {
    private val target = DiscoveryTarget("series", "Saga", "Author")
    private fun book(n: String, title: String = "Book $n", author: String = "Author") =
        CatalogBook("fixture", "$title:$author", title, author, series = "Saga #$n")
    @Test fun savedMembersRemainOfflineAndResumeDoesNotMarkRead() {
        val saved = Book(id = "saved", title = "Book 1", author = "Author", series = "Saga #1",
            tracks = listOf(AudioTrack("file:///fixture.m4b", "Fixture")), positionMs = 1234)
        val result = seriesOverview(target, emptyList(), listOf(saved))
        assertEquals(saved, result.playable)
        assertEquals(1, result.numbered.size)
        assertFalse(result.saved.single().finished)
    }
    @Test fun conflictingPositionsAndOtherAuthorsCannotBecomeNext() {
        val result = seriesOverview(target, listOf(book("1"), book("1", "Conflicting title"), book("2", author = "Other")), emptyList())
        assertEquals(2, result.numbered.size)
        assertNull(result.next)
        assertEquals(2, seriesOverview(DiscoveryTarget("series", "Saga"), listOf(book("1"), book("1", author = "Other")), emptyList()).numbered.size)
    }
    @Test fun alternateEditionsDoNotRepeatWorksAndDecimalExtrasStayVisible() {
        val one = book("1")
        val result = seriesOverview(target, listOf(one, one.copy(sourceId = "second", narrator = "Another narrator"), book("1.5"), book("3")), emptyList())
        assertEquals(listOf("Book 1", "Book 3"), result.numbered.map { it.book.title })
        assertEquals(2, result.numbered.first().offers.size)
        assertEquals("Book 1.5", result.extras.single().book.title)
        assertEquals("Book 1", result.next?.book?.title)
        val completed = Book(title = "Book 1", author = "Author", series = "Saga #1", finished = true)
        assertNull(seriesOverview(target, listOf(one, book("3")), listOf(completed)).next)
    }
    private fun sa(title: String, pos: String?, source: String = "audible", author: String = "Brandon Sanderson") =
        CatalogBook(source, "$source:$title", title, author, series = pos?.let { "The Stormlight Archive #$it" })
    private val stormTarget = DiscoveryTarget("series", "The Stormlight Archive", "Brandon Sanderson")
    private val stormlight = listOf(
        sa("The Way of Kings", "1"), sa("The Way of Kings: The Stormlight Archive, Book 1", "1", "meta"),
        sa("Stormlight Archive 1 - The Way of Kings", null, "abb").copy(series = "The Stormlight Archive"),
        sa("Words of Radiance", "2"), sa("Words of Radiance: Book Two of the Stormlight Archive", "2", "meta"),
        sa("Edgedancer", "2.5"), sa("Edgedancer: Stormlight Archive", "2.5", "meta"),
        sa("Oathbringer", "3"), sa("Oathbringer (Unabridged)", "3", "abb"),
        sa("Dawnshard", "3.5"), sa("Dawnshard: Stormlight Archive", "3.5", "meta"),
        sa("Rhythm of War", "4"), sa("Rhythm of War", "4", "meta", "Brandon Sanderson, Michael Kramer - narrator"),
        sa("Wind and Truth", "5"),
    )
    @Test fun stormlightDuplicatesCollapseToFiveNumberedAndTwoExtras() {
        val result = seriesOverview(stormTarget, stormlight, emptyList())
        assertEquals(5, result.numbered.size)
        assertEquals(2, result.extras.size)
        assertEquals(3, result.numbered.first().offers.size)
        assertEquals("The Way of Kings", result.next?.book?.title)
    }
    @Test fun finishedNonDisplayEditionMarksRowReadAndAdvancesNext() {
        val finished = Book(title = "Stormlight Archive 1 - The Way of Kings", author = "Brandon Sanderson", series = "The Stormlight Archive #1", finished = true)
        val result = seriesOverview(stormTarget, stormlight, listOf(finished))
        assertEquals("Words of Radiance", result.next?.book?.title)
    }
    @Test fun unknownAudioDoesNotBorrowAnotherWorksPlayback() {
        val saved = Book(title = "Unrelated", author = "Author", series = "Saga #4", tracks = listOf(AudioTrack("file:///other", "Other")))
        val result = seriesOverview(target, listOf(book("1")), listOf(saved))
        assertNull(result.playable)
        assertEquals("Book 1", result.next?.book?.title)
    }
    @Test fun libraryShelfAuthorScopeRetainsCreditVariantsAndCompleteCoauthors() {
        val duo = book("1", author = "Alice & Bob")
        val target = DiscoveryTarget("series", "Saga", duo.author)
        val variant = book("2", author = "Bob, Alice, Reader - narrator")
        val other = book("3", author = "Alice")
        val result = seriesOverview(target, listOf(duo, variant, other), emptyList())
        assertEquals(listOf(duo.title, variant.title), result.numbered.map { it.book.title })
        assertEquals(librarySeriesKey(Book(title = duo.title, author = duo.author, series = duo.series)),
            librarySeriesKey(Book(title = variant.title, author = variant.author, series = variant.series)))
    }

    @Test fun corroboratedAliasesMakeOneAccuratelyNamedRowAndKeepOriginalRecordingOffers() {
        val named = book("1", "Across the River: A LitRPG Adventure")
        val genre = book("1", "A LitRPG Adventure").copy(sourceId = "metadata", coverUrl = "https://fixture/cover", narrator = "Reader", durationMs = 123)
        val abb = CatalogBook("audiobookbay", "bare", "Saga", "Author", abbEvidence =
            AbbRecordingEvidence("Saga", "Author", listOf("Saga Across the River Book 1 - 01.mp3")))
        val second = book("2", "A New Shore")
        val result = seriesOverview(target, listOf(genre, named, abb, second), emptyList())
        assertEquals(2, result.numbered.size)
        val first = result.numbered.first()
        assertEquals("Across the River", seriesWorkDisplayTitle(first.offers, target.name))
        assertEquals(setOf(genre, named, abb), first.offers.toSet())
        assertEquals("A New Shore", result.numbered[1].book.title)
    }

    @Test fun identicallyTitledVolumesKeepDistinctOverviewRowKeys() {
        val result = seriesOverview(target, listOf(book("1", "A Shared Name"), book("2", "A Shared Name").copy(id = "second")), emptyList())
        assertEquals(2, result.numbered.size)
        assertEquals(2, result.numbered.map { it.key }.toSet().size)
        assertEquals(listOf("Saga #1", "Saga #2"), result.numbered.map { it.book.series })
    }

}
