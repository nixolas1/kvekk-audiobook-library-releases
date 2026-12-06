package app.mybooks.ui

import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.sources.*
import org.junit.Assert.*
import org.junit.Test

class DiscoverCatalogTest {
    private fun book(id: String, title: String, series: String? = null) =
        CatalogBook("audible", id, title, "Iain M. Banks", series = series)

    private fun prepare(books: List<CatalogBook>, term: String = "Culture", searching: Boolean = false) =
        prepareDiscoverCatalog(books, listOf(SourceInfo("audible", "Audible", "", true)), term, searching) { it.sourceId == "audible" }

    @Test fun browseOrderAndExplicitSortsPreserveAllBooksAndOfferIdentity() {
        val books = listOf(book("3", "Use of Weapons", "Culture #3"), book("1", "Consider Phlebas", "Culture #1"),
            book("2", "Player of Games", "Culture #2"), book("other", "A Different Novel"))
        val catalog = prepare(books)
        assertEquals(books.map { it.title }, catalog.orderedRows(DiscoverSort.BEST, false, false).map { it.title })
        assertEquals(books.map { it.title }.sorted(), catalog.orderedRows(DiscoverSort.TITLE, false, false).map { it.title })
        assertEquals(listOf("Consider Phlebas", "Player of Games", "Use of Weapons", "A Different Novel"),
            catalog.orderedRows(DiscoverSort.SERIES, false, false).map { it.title })
        catalog.rows.forEach { row -> assertEquals(row.title, catalog.groups.getValue(row.key).book.title) }
    }

    @Test fun matchingSeriesFilterUsesNumericOrderAndBestMatchStillRanksSearches() {
        val books = listOf(book("10", "Later", "Culture #10"), book("2", "Earlier", "Culture #2"), book("exact", "The Culture"))
        val catalog = prepare(books, "the culture", searching = true)
        assertEquals(listOf("Culture"), catalog.matchingSeries)
        assertEquals("The Culture", catalog.orderedRows(DiscoverSort.BEST, true, false).first().title)
        assertEquals(listOf("Earlier", "Later"), catalog.orderedRows(DiscoverSort.TITLE, true, true).map { it.title })
    }

    @Test fun metadataEnrichesTheWorkButDoesNotBecomeAnAcquisitionSource() {
        val audio = book("audio", "A Book").copy(durationMs = 3_600_000, sizeBytes = 20_000_000, priceLabel = "USD 5")
        val metadata = audio.copy(sourceId = "org.openlibrary.metadata", coverUrl = "https://example.org/cover.jpg", description = "Description")
        val unavailable = audio.copy(id = "unavailable", sourceId = "unavailable", title = "Unavailable")
        val catalog = prepare(listOf(audio, metadata, unavailable, metadata.copy(id = "only", title = "Metadata only")))
        val row = catalog.rows.single()
        assertEquals("Audible", row.sources)
        assertEquals(metadata.coverUrl, row.cover)
        assertTrue(row.meta.contains("1 h")); assertTrue(row.meta.contains("USD 5"))
        assertEquals(listOf(audio, metadata), catalog.groups.getValue(row.key).offers)
    }

    @Test fun genuineSeriesLabelStaysSeparateFromRecordingMetadataAndMissingSeriesStaysAbsent() {
        val catalog = prepare(listOf(book("series", "A Book", "The Culture #3").copy(durationMs = 3_600_000), book("standalone", "Standalone")))
        val series = catalog.rows.first { it.title == "A Book" }
        assertEquals("The Culture #3", series.seriesLabel)
        assertEquals("The Culture", series.seriesName)
        assertEquals(3.0, series.seriesPosition)
        assertFalse(series.meta.contains("Culture"))
        assertTrue(series.meta.contains("1 h"))
        assertNull(catalog.rows.first { it.title == "Standalone" }.seriesLabel)
    }

    @Test fun onDeviceIndexMatchesNormalizedWorksAndExcludesUnsavedAudio() {
        val audio = AudioTrack("file:///book.m4b", "book.m4b")
        val saved = listOf(
            Book(title = "The Player of Games (Unabridged)", author = "Iain M. Banks", tracks = listOf(audio)),
            Book(title = "Use of Weapons", author = "Iain M. Banks"),
        )
        val keys = discoverLocalWorkKeys(saved)
        assertEquals(setOf(catalogWorkKey(book("match", "Player of Games"))), keys)
        assertFalse(catalogWorkKey(book("missing", "Use of Weapons")) in keys)
        assertTrue(discoverLocalWorkKeys(emptyList()).isEmpty())
    }
}
