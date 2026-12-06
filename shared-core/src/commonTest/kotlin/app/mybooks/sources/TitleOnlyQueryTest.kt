package app.mybooks.sources

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TitleOnlyQueryTest {
    @Test fun stripsAuthorVotedByResults() {
        val dune = CatalogBook("a", "1", "Dune", "Frank Herbert")
        val messiah = CatalogBook("a", "2", "Dune Messiah", "Frank Herbert")
        assertEquals("dune", SearchRanking.titleOnlyQuery("dune frank herbert", listOf(dune, messiah)))
        assertEquals("Dune", SearchRanking.titleOnlyQuery("Frank Herbert Dune", listOf(dune)))
        assertNull(SearchRanking.titleOnlyQuery("dune", listOf(dune)))
        assertNull(SearchRanking.titleOnlyQuery("dune asimov", listOf(dune)))
        assertNull(SearchRanking.titleOnlyQuery("frank herbert", listOf(dune)))
        assertNull(SearchRanking.titleOnlyQuery("dune frank", listOf(CatalogBook("a", "3", "Dune", "Unknown author"))))
    }
}
