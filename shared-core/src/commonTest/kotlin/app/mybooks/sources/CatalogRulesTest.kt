package app.mybooks.sources

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class CatalogRulesTest {
    private val rules = CatalogRules()
    private fun book(title: String, author: String = "Neil Gaiman & Terry Pratchett", source: String = "a") =
        CatalogBook(source, title, title, author)

    @Test fun audibleMarketingSubtitleMatchesNumberedAbbTitleWithoutChangingIdentity() {
        val seed = CatalogBook("audible", "chrysalis", "Chrysalis: The Antventure Begins: A LitRPG Adventure", "RinoZ", series = "Chrysalis #1")
        val abb = CatalogBook("audiobookbay", "one", "Chrysalis Book 1 - The Antventure Begins", "RinoZ")
        assertEquals("The Antventure Begins", rules.detailSearchTitle(seed))
        assertTrue(rules.sameDetailWork(seed, abb))
        assertTrue(rules.sameDetailWork(abb, seed))
        assertNotEquals(rules.workKey(seed), rules.workKey(abb))
        listOf(
            abb.copy(title = "Chrysalis Book 2 - The Antventure Begins"),
            abb.copy(author = "Another Author"),
            abb.copy(title = "Chrysalis Book 1 - The Antventure Continues"),
            abb.copy(title = "Chrysalis Books 1-3 - The Antventure Begins"),
            abb.copy(series = "Other Series #1"),
        ).forEach { assertFalse(rules.sameDetailWork(seed, it), it.title) }
    }

    @Test fun genrePromisesAreRemovedButDistinctiveSubtitlesAreKept() {
        val seed = CatalogBook("audible", "one", "Dungeon Crawler Carl: A LitRPG Adventure", "Matt Dinniman", series = "Dungeon Crawler Carl #1")
        assertEquals("Dungeon Crawler Carl", rules.detailSearchTitle(seed))
        assertTrue(rules.sameDetailWork(seed, seed.copy(sourceId = "audiobookbay", title = "Dungeon Crawler Carl Book 1")))
        val numbered = seed.copy(title = "1% Lifesteal, Volume 4: A Shapeshifter LitRPG", series = "1% Lifesteal #4")
        assertEquals("1% Lifesteal, Volume 4", rules.detailSearchTitle(numbered))
        val distinctive = seed.copy(title = "Dune: The Butlerian Jihad", series = null)
        assertEquals(distinctive.title, rules.detailSearchTitle(distinctive))
        assertFalse(rules.sameDetailWork(distinctive, distinctive.copy(sourceId = "audiobookbay", title = "Dune")))
    }

    @Test fun knownSeriesPrefixAndAppendedVolumeUseTheSameCore() {
        val seed = CatalogBook("audible", "syl", "Syl: Diffusion", "Lunadea", series = "Syl #3")
        val abb = CatalogBook("audiobookbay", "syl-three", "Syl: Diffusion, Book 3", "Lunadea")
        assertTrue(rules.sameDetailWork(seed, abb))
        assertTrue(rules.sameDetailWork(abb, seed))
        assertTrue(rules.sameDetailWork(seed, abb.copy(title = "Syl: Diffusion, Book III")))
        assertFalse(rules.sameDetailWork(seed.copy(series = null), abb))
        assertFalse(rules.sameDetailWork(seed, abb.copy(title = "Syl: Diffusion, Book 2")))
    }

    @Test fun repeatedKnownSeriesDecorationsPreserveAllVolumeEvidence() {
        val examples = listOf(
            Triple("He Who Fights with Monsters 2", "He Who Fights with Monsters", "Shirtaloon"),
            Triple("Defiance of the Fall 2", "Defiance of the Fall", "TheFirstDefier, JF Brink"),
            Triple("The Primal Hunter 2", "The Primal Hunter", "Zogarth"),
            Triple("Azarinth Healer 2", "Azarinth Healer", "Rhaegar"),
            Triple("Life Reset: EvP", "Life Reset", "Shemer Kuznits"),
        )
        examples.forEach { (title, series, author) ->
            val seed = CatalogBook("audible", "seed", "$title: A LitRPG Adventure", author, series = "$series #2")
            val abb = CatalogBook("audiobookbay", "two", "$series Book 2 - $title", author)
            if (title.endsWith(" 2")) assertEquals(title, rules.detailSearchTitle(seed))
            assertTrue(rules.sameDetailWork(seed, abb), title)
            assertTrue(rules.sameDetailWork(abb, seed), title)
            listOf(
                abb.copy(title = "$series Book 3 - $title"),
                abb.copy(title = "$series Book 2 - Unrelated Title"),
                abb.copy(title = "$series Book 2 - $series 3"),
                abb.copy(title = "$series Book 2 - $series Book 3"),
                abb.copy(title = "$series Book 2 - $title Omnibus"),
                abb.copy(author = "Another Author"),
                abb.copy(series = "Different Series #2"),
            ).forEach { assertFalse(rules.sameDetailWork(seed, it), it.title) }
        }
    }

    @Test fun canonicalDecompositionPreservesInternationalSearch() {
        assertEquals("amelie deja vu", rules.normalize("Amélie — Déjà vu!"))
        assertEquals(rules.normalize("Amélie"), rules.normalize("Ame\u0301lie"))
        assertEquals("文化", rules.normalize("文化"))
    }

    @Test fun compatibilityIdentityRetainsExistingLigatureBehavior() {
        assertEquals("oﬃce", rules.normalize("Oﬃce"))
        assertEquals(rules.workKey(book("Office")), rules.workKey(book("Oﬃce")))
        assertEquals("мир и воина", rules.normalize("Мир — и война!"))
    }

    @Test fun identityIgnoresRecordingAnnotationsAndAuthorOrdering() {
        assertEquals(rules.workKey(book("The Good Omens (Unabridged)")),
            rules.workKey(book("Good Omens", "Terry Pratchett, Neil Gaiman", "b")))
        assertNotEquals(rules.workKey(book("Good Omens (Book 1)")), rules.workKey(book("Good Omens (Book 2)")))
    }

    @Test fun unknownAuthorsKeepSourceIdentity() {
        assertNotEquals(rules.workKey(book("Dune", "Unknown author", "a")),
            rules.workKey(book("Dune", "Unknown author", "b")))
    }

    @Test fun nativeConvenienceOverloadsUseExistingRules() {
        val candidate = book("Dune (Unabridged)", "Frank Herbert")
        assertEquals(rules.workKey(candidate), rules.workKey(candidate.sourceId, candidate.id, candidate.title, candidate.author))
        assertEquals(rules.score("dune", candidate), rules.score("dune", candidate.title, candidate.author, candidate.series))
    }

    @Test fun facadeUsesExistingRankingRules() {
        val candidates = listOf(book("Children of Dune"), book("Dune Messiah"), book("Dune"))
        assertEquals(listOf("Dune", "Dune Messiah", "Children of Dune"), rules.rank("dune", candidates).map { it.title })
        assertEquals(SearchRanking.score("dune", candidates.last()), rules.score("dune", candidates.last()))
    }
}
