package app.mybooks.sources

import kotlin.test.Test
import kotlin.test.assertEquals

class MergedRankingTest {
    private fun cb(src: String, id: String, title: String, author: String = "", series: String? = null, isbn: String? = null) =
        CatalogBook(src, id, title, author, series = series, isbn = isbn)

    private fun both(q: String, l: List<CatalogBook>): List<String> {
        val a = SearchRanking.rankMerged(q, l).map { it.sourceId + it.id }
        assertEquals(a, SearchRanking.rankMerged(q, l.reversed()).map { it.sourceId + it.id })
        return a
    }

    @Test fun unrelatedDroppedButKeptWhenAlone() {
        val dune = cb("a", "1", "Dune", "Frank Herbert")
        val cook = cb("b", "2", "Cooking Basics", "Chef")
        assertEquals(listOf("a1"), both("dune", listOf(cook, dune)))
        assertEquals(listOf("b2"), both("dune", listOf(cook)))
    }

    @Test fun roundRobinAcrossSources() {
        val l = listOf("a", "b", "c").flatMap { s -> (1..3).map { cb(s, "$it", "Dune Part $it") } }
        assertEquals(listOf("a1", "b1", "c1", "a2", "b2", "c2", "a3", "b3", "c3"), both("dune", l))
    }

    @Test fun seriesKeepsReadingOrder() {
        val l = listOf(
            cb("b", "1", "Consider Phlebas", "Iain M. Banks", "Culture #1"),
            cb("a", "2", "The Player of Games", "Iain M. Banks", "Culture #2"),
            cb("b", "3", "Use of Weapons", "Iain M. Banks", "Culture #3"),
        )
        assertEquals(listOf("b1", "a2", "b3"), both("the culture", l))
    }

    @Test fun isbnMatchKept() {
        val a = cb("a", "1", "Unrelated Words", isbn = "978-0-441-17271-9")
        assertEquals(1.0, SearchRanking.coverage("9780441172719", a))
        assertEquals(listOf("a1"), both("9780441172719", listOf(a, cb("b", "3", "Other"))))
    }

    @Test fun accentsFold() {
        assertEquals(1.0, SearchRanking.coverage("Les Misérables", cb("a", "1", "Les Miserables")))
    }
}
