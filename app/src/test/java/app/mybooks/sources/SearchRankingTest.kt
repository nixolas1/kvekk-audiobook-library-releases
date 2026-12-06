package app.mybooks.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRankingTest {
    private fun cb(title: String, author: String = "", id: String = title, series: String? = null) =
        CatalogBook("s", id, title, author, series = series)

    @Test fun variantsStripBracketsThenSubtitle() {
        assertEquals(listOf("We Are Legion (We Are Bob)", "We Are Legion"), SearchRanking.queryVariants("We Are Legion (We Are Bob)"))
        assertEquals(listOf("Dune: Messiah", "Dune"), SearchRanking.queryVariants("Dune: Messiah"))
        assertEquals(listOf("Unsouled"), SearchRanking.queryVariants(" Unsouled "))
    }

    @Test fun exactBeatsPrefixBeatsContains() {
        val ranked = SearchRanking.rank(
            "dune",
            listOf(cb("Children of Dune"), cb("Dune Messiah"), cb("Dune"), cb("Unrelated")),
        ).map { it.title }
        assertEquals(listOf("Dune", "Dune Messiah", "Children of Dune"), ranked)
    }

    @Test fun diacriticsAndPunctuationIgnored() {
        assertTrue(SearchRanking.score("amelie", cb("Amélie!")) >= 1000)
    }

    @Test fun sameTitleDifferentAuthorsBothKeptAndAuthorMatchLifts() {
        val shus = cb("Unsouled", "Neal Shusterman", "a")
        val wight = cb("Unsouled", "Will Wight", "b")
        assertEquals(listOf("b", "a"), SearchRanking.rank("unsouled wight", listOf(shus, wight)).map { it.id })
        assertEquals(2, SearchRanking.rank("unsouled", listOf(shus, wight)).size)
    }

    @Test fun duplicateIdsCollapsedAndNoMatchStillReturnsServerResults() {
        assertEquals(1, SearchRanking.rank("x", listOf(cb("A", id = "1"), cb("A", id = "1"))).size)
        assertEquals(1, SearchRanking.rank("zzz", listOf(cb("Completely Different"))).size)
    }

    @Test fun stableForEqualScores() {
        val l = listOf(cb("B", id = "1"), cb("B", id = "2"), cb("B", id = "3"))
        assertEquals(listOf("1", "2", "3"), SearchRanking.rank("b", l).map { it.id })
    }

    private val banks = "Iain M. Banks"
    private fun culture() = listOf(
        cb("Use of Weapons", banks, "uow", "Culture #3"),
        cb("Consider Phlebas", banks, "cp", "Culture #1"),
        cb("The Player of Games", banks, "pog", "Culture #2"),
    )

    @Test fun cultureSeriesOutranksIncidentalWordsAndKeepsReadingOrder() {
        val results = listOf(cb("The Culture Code", "Daniel Coyle", "code"), cb("Culture Shock", "Someone", "shock")) + culture() + cb("Cooking", "X", "x")
        val ranked = SearchRanking.rank("the culture", results).map { it.id }
        assertEquals(listOf("cp", "pog", "uow", "shock", "code"), ranked)
    }

    @Test fun exactTitleMatchesIgnoreLeadingArticlesAreIgnored() {
        val ranked = SearchRanking.rank("player of games", culture() + cb("Player of Games", "Other", "exact")).map { it.id }
        assertEquals(setOf("pog", "exact"), ranked.toSet()) // both are exact title matches; unrelated Culture books drop out
        assertEquals(2, ranked.size)
        assertTrue(SearchRanking.score("the player of games", cb("Player of Games")) >= 1000)
    }

    @Test fun authorAndSeriesWordsTogetherMatch() {
        val ranked = SearchRanking.rank("iain banks culture", culture() + cb("Banking Basics", "Pat Smith", "b")).map { it.id }
        assertEquals(listOf("cp", "pog", "uow"), ranked.take(3))
        assertTrue(SearchRanking.score("iain m banks", cb("Excession", banks)) > SearchRanking.score("iain m banks", cb("Banking Basics", "Pat Smith")))
    }

    @Test fun rankAllKeepsIrrelevantResultsLastAndIgnoresInputOrder() {
        val a = culture() + cb("Cooking", "X", "x")
        assertEquals(listOf("cp", "pog", "uow", "x"), SearchRanking.rankAll("culture", a).map { it.id })
        assertEquals(SearchRanking.rankAll("culture", a), SearchRanking.rankAll("culture", a.reversed()))
    }

    @Test fun annotationsOnlyStripKnownRecordingTerms() {
        assertEquals("Dune", SearchRanking.stripAnnotations("Dune (Unabridged)"))
        assertEquals("Dune", SearchRanking.stripAnnotations("Dune [MP3 128 kbps] (Audio Book)"))
        assertEquals("Dune (Book 1)", SearchRanking.stripAnnotations("Dune (Book 1)"))
        assertEquals("We Are Legion (We Are Bob)", SearchRanking.stripAnnotations("We Are Legion (We Are Bob)"))
    }

    @Test fun variantsAlsoDropLeadingArticle() {
        assertEquals(listOf("The Culture", "Culture"), SearchRanking.queryVariants("The Culture"))
    }
}
