package app.mybooks.ui

import app.mybooks.sources.CatalogBook
import org.junit.Assert.*
import org.junit.Test

class SourceResultsTest {
    @Test fun suggestionsCutSubtitleAndSeriesNumberBeforeTryingAuthor() {
        val query = "Beware of Chicken 6: A Xianxia Cultivation Novel"
        val expected = listOf("Beware of Chicken 6", "Beware of Chicken", "Beware of Chicken Casualfarmer", "Casualfarmer")
        assertEquals(expected, sourceSearchSuggestions(query, "Casualfarmer"))
        assertEquals(expected, sourceSearchSuggestions(query, "Casualfarmer", "Beware of Chicken #6"))
    }
    @Test fun peerQuerySuggestionsDoNotRepeatAuthorSurname() {
        val suggestions = sourceSearchSuggestions("Old Mans War John Scalzi", "John Scalzi")
        assertEquals(listOf("Old Mans War", "Old Mans War Scalzi", "John Scalzi"), suggestions)
        assertFalse(suggestions.any { it.endsWith("Scalzi Scalzi") })
    }
    @Test fun suggestionsHandleBookAndArcSubtitles() {
        assertEquals(listOf("The Wandering Inn"), sourceSearchSuggestions("The Wandering Inn - Book 2", null))
        assertEquals(listOf("Mother of Learning"), sourceSearchSuggestions("Mother of Learning: Arc 1", null))
        listOf(" 2", " Book 2", " Vol. 2", " Volume 2", "#2", ", Book 2", " Part 2").forEach { suffix ->
            assertEquals(listOf("The Wandering Inn"), sourceSearchSuggestions("The Wandering Inn$suffix", null))
        }
        listOf(" – Book 2", " — Book 2", " (Book 2)", " [Book 2]").forEach { subtitle ->
            assertEquals(listOf("The Wandering Inn"), sourceSearchSuggestions("The Wandering Inn$subtitle", null))
        }
        assertEquals(listOf("The Notebook"), sourceSearchSuggestions("The Notebook 2", null))
        assertTrue(sourceSearchSuggestions("1984", null).isEmpty())
    }
    @Test fun shortTitleSuggestionsUseFirstAuthorAndNeverRepeatQuery() {
        assertEquals(listOf("Dune Herbert", "Frank Herbert"), sourceSearchSuggestions("Dune", "Frank Herbert, Brian Herbert"))
        assertTrue(sourceSearchSuggestions("Dune", "Unknown author").isEmpty())
    }
    @Test fun suggestionsDeduplicateIgnoringCaseAndWhitespaceAndRespectCap() {
        assertEquals(listOf("Dune Herbert", "Frank Herbert"), sourceSearchSuggestions("  Dune  ", "Frank  Herbert", " dUnE #2"))
        assertEquals(listOf("Dune"), sourceSearchSuggestions("Dune: Novel", "dUnE", " DUNE #2"))
        assertEquals(listOf("Beware of Chicken 6", "Beware of Chicken"), sourceSearchSuggestions("Beware of Chicken 6: A Novel", "Casualfarmer", max = 2))
        assertTrue(sourceSearchSuggestions("Dune", "Frank Herbert", max = 0).isEmpty())
        assertTrue(sourceSearchSuggestions("Dune", "Frank Herbert", max = -1).isEmpty())
        assertTrue(sourceSearchSuggestions("A: Novel", null).isEmpty())
    }
    @Test fun suggestionsUseDistinctSeriesNameBeforeAuthor() {
        assertEquals(listOf("The Chronicles", "Dune Herbert", "Frank Herbert"), sourceSearchSuggestions("Dune", "Frank Herbert", "The Chronicles, Book 6"))
    }
    @Test fun longTitleFallbackKeepsLeadingArticleAndConnectingWords() {
        assertEquals(listOf("The Long Road Home"), sourceSearchSuggestions("The Long Road Home Across Strange Lands", null))
        assertTrue(sourceSearchSuggestions("The Long Road Home", null).isEmpty())
    }
    @Test fun bestMatchRanksTargetAuthorAndKeepsLooseCandidatesWithTheirOwnFacts() {
        val loose = CatalogBook("abb", "bundle", "Dune collection", "Frank Herbert", narrator = "Bundle reader", sizeBytes = 900)
        val wrongAuthor = CatalogBook("abb", "wrong", "Dune", "Other Author")
        val target = CatalogBook("abb", "target", "Dune", "Frank Herbert", narrator = "Target reader", sizeBytes = 100)
        val foreign = target.copy(sourceId = "other")
        val groups = sourceResultGroups("abb", listOf(loose, wrongAuthor, foreign, target, target), "Dune", "Frank Herbert")
        assertEquals(listOf("target", "wrong", "bundle"), groups.map { it.book.id })
        val bundle = groups.last()
        assertEquals(loose, bundle.book)
        assertEquals(listOf(loose), bundle.offers)
        assertEquals("Bundle reader", bundle.displayOffer(loose).narrator)
        assertEquals(900L, bundle.displayOffer(loose).sizeBytes)
    }
    @Test fun soulseekKeepsEachPeerReleaseAndItsOwnRecordingFacts() {
        val mp3 = CatalogBook("soulseek", "peer-mp3", "Old Man's War", "John Scalzi",
            sizeBytes = 120_000_000, availabilityLabel = "MP3 · 64 kbps · Ready now")
        val m4b = mp3.copy(id = "peer-m4b", sizeBytes = 250_000_000, availabilityLabel = "M4B · 128 kbps · Ready now")
        val groups = sourceResultGroups("soulseek", listOf(mp3, m4b, mp3), "Old Mans War John Scalzi", "John Scalzi")
        assertEquals(2, groups.size)
        assertEquals(setOf(mp3, m4b), groups.map { it.book }.toSet())
        groups.forEach { assertEquals(listOf(it.book), it.offers) }
        assertEquals(2, groups.map { it.key }.distinct().size)
    }
        @Test fun detailEligibilityMatchesOnlyRegisteredSourceAndKnownRecordingAliases() {
        assertTrue(detailSourceContains("audible", "audible.owned"))
        assertTrue(detailSourceContains("no.deichman.libby", "libby"))
        assertFalse(detailSourceContains("no.deichman.libby", "libby.community"))
        assertFalse(detailSourceContains("soulseek", "audible.owned"))
        assertFalse(detailSourceContains("audible", "soulseek"))
        assertFalse(detailSourceContains("no.deichman.libby", "other.library"))
    }
    @Test fun audibleSourceIncludesOwnedRecordsButOtherSourcesDoNot() {
        val owned = CatalogBook("audible.owned", "owned", "Dune", "Frank Herbert")
        assertEquals(listOf(owned), sourceResultGroups("audible", listOf(owned)).map { it.book })
        assertTrue(sourceResultGroups("abb", listOf(owned)).isEmpty())
    }
}
