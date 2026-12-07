package app.mybooks.companion

import org.junit.Assert.*
import org.junit.Test

class CompanionRankingTest {
    @Test fun illustratedLargeEditionWinsAndDeduplicates() {
        val large = result()
        val small = result(size = "6 MB", md5 = "a".repeat(32))
        val ranked = CompanionRanking.rank("Earthsea", "Ursula K. Le Guin", listOf(large, small), listOf(large, small))
        assertEquals(2, ranked.size)
        assertEquals(large.md5, ranked.first().md5)
        assertTrue(ranked.first().illustratedQuery)
        assertEquals(12, ranked.first().score)
    }
    @Test fun filtersFormatsAndIncompatibleAuthors() {
        assertTrue(CompanionRanking.rank("Earthsea", "Ursula Le Guin", listOf(result(extension = "mobi"), result(extension = "azw3"), result(author = "Someone Else")), emptyList()).isEmpty())
    }
    @Test fun tiesUseSizeThenYear() {
        val entries = listOf(result(size = "9 MB", year = 2014, md5 = "a".repeat(32)), result(size = "10 MB", year = 2010, md5 = "b".repeat(32)), result(size = "10 MB", year = 2020, md5 = "c".repeat(32)))
        assertEquals(listOf("c", "b", "a"), CompanionRanking.rank("Earthsea", "Le Guin", entries, emptyList()).map { it.md5.take(1) })
        assertEquals(653_000L, parseCompanionSize("653 kB"))
    }
    @Test fun workIdentityPrecedesEditionBonuses() {
        assertTrue(CompanionRanking.titleCompatible("Dune", "Dune: Illustrated edition"))
        assertTrue(CompanionRanking.titleCompatible("Dune", "Dune (Deluxe Edition)"))
        assertFalse(CompanionRanking.titleCompatible("Dune", "Children of Dune"))
        assertFalse(CompanionRanking.titleCompatible("Dune", "Dune Messiah"))
        assertFalse(CompanionRanking.authorCompatible("John Steinbeck", "John Grisham"))
        assertTrue(CompanionRanking.authorCompatible("John Steinbeck", "Steinbeck, J."))
        assertTrue(CompanionRanking.authorCompatible("J. R. R. Tolkien", "John Ronald Reuel Tolkien"))
    }
    @Test fun scanSuffixesPreserveWorkIdentityForAlternativeFormats() {
        val title = "Alice’s Adventures in Wonderland"
        for (suffix in listOf("Scan", "Scans", "Scanned", "Scanned edition")) {
            assertTrue(CompanionRanking.titleCompatible(title, "$title $suffix"))
        }
        assertFalse(CompanionRanking.titleCompatible(title, "Through the Looking Glass Scans"))
        assertFalse(CompanionRanking.titleCompatible("Dune", "Children of Dune Scans"))
        assertFalse(CompanionRanking.titleCompatible("Dune", "Dune Messiah Scanned edition"))
    }
    @Test fun initialsDoNotEstablishAuthorCompatibility() {
        assertFalse(CompanionRanking.authorCompatible("A. B. Smith", "A. B. Jones"))
        assertTrue(CompanionRanking.authorCompatible("Ursula K. Le Guin", "Le Guin, Ursula K."))
    }
}
