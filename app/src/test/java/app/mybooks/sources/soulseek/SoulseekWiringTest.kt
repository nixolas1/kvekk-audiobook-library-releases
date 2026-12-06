package app.mybooks.sources.soulseek

import app.mybooks.data.defaultSourceOrder
import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.UrlRules
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.CatalogSearchBatch
import app.mybooks.sources.DOWNLOAD_ONLY_SOURCES
import app.mybooks.sources.OFF_BY_DEFAULT_SOURCES
import app.mybooks.sources.searchDetailCatalogs
import app.mybooks.sources.sourceEnabled
import app.mybooks.sources.audible.AudibleParsers
import app.mybooks.sources.soulseekDetailQuery
import app.mybooks.ui.detailSourceEditions
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoulseekWiringTest {

    @Test
    fun soulseekIsOffByDefaultAndDownloadOnly() {
        assertTrue(SoulseekSource.ID in OFF_BY_DEFAULT_SOURCES)
        assertTrue(SoulseekSource.ID in DOWNLOAD_ONLY_SOURCES)
        assertFalse(sourceEnabled(null, SoulseekSource.ID))
        assertTrue(sourceEnabled(setOf(SoulseekSource.ID), SoulseekSource.ID))
    }

    @Test
    fun defaultSourceOrderPlacesSoulseekAfterAudiobookBay() {
        val abbIndex = defaultSourceOrder.indexOf("audiobookbay")
        val soulseekIndex = defaultSourceOrder.indexOf(SoulseekSource.ID)
        assertTrue(abbIndex >= 0)
        assertEquals(abbIndex + 1, soulseekIndex)
    }

    @Test
    fun detailSourceEditionsCollapsesMultipleSoulseekOffersIntoOneGroup() {
        val audible = CatalogBook("audible", "B001234567", "Dune", "Frank Herbert")
        val slsk1 = CatalogBook(
            sourceId = SoulseekSource.ID,
            id = "0123456789abcdef01234567",
            title = "Dune",
            author = "Frank Herbert",
            availabilityLabel = "M4B · 128 kbps · Free slot",
        )
        val slsk2 = CatalogBook(
            sourceId = SoulseekSource.ID,
            id = "fedcba9876543210fedcba98",
            title = "Dune",
            author = "Frank Herbert",
            availabilityLabel = "MP3 · 64 kbps · Queue: 2",
        )
        val groups = detailSourceEditions(listOf(audible, slsk1, slsk2), ownedLibroIds = emptySet())
        assertEquals(2, groups.size)
        val slskGroup = groups.single { it.first().sourceId == SoulseekSource.ID }
        assertEquals(listOf(slsk1, slsk2), slskGroup)
    }

    @Test
    fun detailCatalogSearchOnlyRunsCatalogLookup() = runBlocking {
        val seed = CatalogBook("audible", "B002V1O7D2", "Old Man's War", "John Scalzi")
        val queries = mutableListOf<String>()
        val result = searchDetailCatalogs(seed, abbEnabled = false,
            searchAll = { queries += it; CatalogSearchBatch(listOf(seed), emptyMap(), 0) },
            searchAbb = { error("ABB disabled") })
        assertEquals(listOf(seed), result.books)
        assertEquals(listOf("Old Man's War"), queries)
        assertEquals("Old Mans War John Scalzi", soulseekDetailQuery(seed))
    }

    @Test
    fun liveAudibleMetadataBuildsWorkAndAuthorQuery() {
        // Anonymous US catalog response captured 2026-12-03, ASIN B002V1O7D2.
        val body = javaClass.getResourceAsStream("/audible/old-mans-war-search.json")!!.bufferedReader().use { it.readText() }
        val book = AudibleParsers.products(body, "audible").books.single()
        assertEquals("Old Man's War", book.title)
        assertEquals("John Scalzi", book.author)
        assertEquals("Old Mans War John Scalzi", soulseekDetailQuery(book))
    }

    @Test
    fun soulseekQueryKeepsTheWorkBeforeGenreAndSeriesDecoration() {
        val seed = CatalogBook("audible", "B002V1O7D2",
            "Old Man's War, Book 1: Military Science Fiction Adventure", "John Scalzi", series = "Old Man's War #1")
        assertEquals("Old Mans War John Scalzi", soulseekDetailQuery(seed))
        assertEquals("Old Mans War John Scalzi", soulseekDetailQuery(seed.copy(title = "Old Man's War: Military Science Fiction Adventure")))
    }

    @Test
    fun soulseekQueryPreservesNamedWorksAfterKnownSeriesPrefixes() {
        val seed = CatalogBook("audible", "B002V9ZFSK",
            "Old Man's War, Book 2: The Ghost Brigades", "John Scalzi", series = "Old Man's War #2")
        assertEquals("The Ghost Brigades John Scalzi", soulseekDetailQuery(seed))
        assertEquals("The Ghost Brigades John Scalzi", soulseekDetailQuery(seed.copy(title = "Old Man's War: The Ghost Brigades")))
    }

    @Test
    fun urlRulesValidatesSoulseekLocators() {
        assertNull(UrlRules.problem("soulseek:0123456789abcdef01234567", TransferKind.SOULSEEK))
        assertNotNull(UrlRules.problem("soulseek:short", TransferKind.SOULSEEK))
        assertNotNull(UrlRules.problem("soulseek:../etc/passwd", TransferKind.SOULSEEK))
        assertNotNull(UrlRules.problem("https://example.com/book.mp3", TransferKind.SOULSEEK))
        assertNotNull(UrlRules.problem("soulseek:0123456789ABCDEF01234567", TransferKind.SOULSEEK))
    }

    @Test
    fun soulseekDetailQuerySanitizesPunctuationAndApostrophes() {
        val seed = CatalogBook(
            sourceId = "audible",
            id = "B003G4W49C",
            title = "Ender's Game: Author's Definitive Edition",
            author = "Orson Scott Card",
        )
        assertEquals("Enders Game Orson Scott Card", soulseekDetailQuery(seed))
    }
}
