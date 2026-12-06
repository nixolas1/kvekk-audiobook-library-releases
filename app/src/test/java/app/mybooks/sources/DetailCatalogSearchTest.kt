package app.mybooks.sources

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DetailCatalogSearchTest {
    private val seed = CatalogBook("audible", "one", "Defiance of the Fall: A LitRPG Adventure", "TheFirstDefier, JF Brink", series = "Defiance of the Fall #1")
    private val exact = CatalogBook("audiobookbay", "one", "Defiance of the Fall", "TheFirstDefier")
    private fun batch(vararg books: CatalogBook) = CatalogSearchBatch(books.toList(), emptyMap(), 0)

    @Test fun onlyAbbGetsOneSpecificRetryAndFirstPageFactsStayIntact() = runBlocking {
        val calls = mutableListOf<String>()
        val wrongVolume = exact.copy(id = "two", title = "Defiance of the Fall 2")
        val first = seed.copy(narrator = "Original Reader", durationMs = 100)
        val result = searchDetailCatalogs(seed, true,
            searchAll = { calls += "all:$it"; batch(first, wrongVolume) },
            searchAbb = { calls += "abb:$it"; batch(exact, seed.copy(id = "must-not-merge")) })
        assertEquals(listOf("all:Defiance of the Fall", "abb:Defiance of the Fall 1"), calls)
        assertEquals(listOf(first, wrongVolume, exact), result.books)
        assertEquals("Original Reader", result.books.first().narrator)
        assertEquals(listOf(exact), result.books.filter { it.sourceId == "audiobookbay" && sameDetailWork(seed, it) })
    }

    @Test fun disabledAbbExistingMatchAndFailedAbbDoNotTriggerRetry() = runBlocking {
        val cases = listOf(false to batch(seed), true to batch(exact),
            true to batch(seed).copy(failures = mapOf("audiobookbay" to "Sign in required")))
        cases.forEach { (enabled, initial) ->
            val result = searchDetailCatalogs(seed, enabled, { initial }, { error("Unexpected ABB retry") })
            assertEquals(initial, result)
        }
    }

    @Test fun noDistinctAlternateDoesNotRepeatSameQuery() = runBlocking {
        val generic = seed.copy(title = "Defiance of the Fall: Book One")
        assertEquals("Defiance of the Fall 1", detailSearchTitle(generic))
        val calls = mutableListOf<String>()
        searchDetailCatalogs(generic, true, { batch() }, { calls += it; batch() })
        assertEquals(listOf("Defiance of the Fall"), calls)
        Unit
    }

    @Test fun retryFailureKeepsInitialResultsAndCancellationPropagates() = runBlocking {
        val initial = batch(seed)
        val failed = searchDetailCatalogs(seed, true, { initial }, { throw IllegalStateException("offline") })
        assertEquals(initial.books, failed.books)
        assertEquals("Source unavailable", failed.failures["audiobookbay"])
        try {
            searchDetailCatalogs(seed, true, { initial }, { throw CancellationException("left detail") })
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
    }
    @Test fun realJoinedTitleNeedsNumberedThenBareSeriesAndKeepsOriginalOffer() = runBlocking {
        val seed = CatalogBook("audible", "two", "Trust and Consequences: A LitRPG Adventure", "Alexander Wales", series = "Worth the Candle #2")
        val abb = CatalogBook("audiobookbay", "/abss/two/", "Worth the Candle - Trustand Consequences - Book2", "Alexander Wales")
        val evidence = AbbRecordingEvidence(abb.title, abb.author, listOf(
            "WorththeCandleTrustandConsequencesPart1WorththeCandleBook2.m4a",
            "WorththeCandleTrustandConsequencesPart2WorththeCandleBook2.m4a"))
        val calls = mutableListOf<String>()
        val detailCalls = mutableListOf<String>()
        val result = searchDetailCatalogs(seed, true,
            { calls += "all:$it"; batch(seed, *Array(8) { CatalogBook("audiobookbay", "initial$it", "Unrelated Book $it", "Someone Else") }) },
            { query -> calls += "abb:$query"; if (query == "Worth the Candle") batch(abb) else batch(*Array(8) { CatalogBook("audiobookbay", "irrelevant$it", "Other Story $it", "Another Author") }) },
            { detailCalls += it.id; it.copy(abbEvidence = evidence) })
        assertEquals(listOf("all:Trust and Consequences", "abb:Worth the Candle 2", "abb:Worth the Candle"), calls)
        assertEquals(listOf(abb.id), detailCalls)
        val actual = result.books.single { it.sourceId == "audiobookbay" && it.id == abb.id }
        assertEquals(abb.copy(abbEvidence = evidence), actual)
        assertTrue(sameDetailWork(seed, actual))
    }

    @Test fun openingBareAbbBookOneSearchesCatalogsAndKeepsVerifiedSeedForSymmetricMatching() = runBlocking {
        val abb = CatalogBook("audiobookbay", "/abss/one/", "Worth the Candle", "Alexander Wales")
        val native = CatalogBook("audible", "one", "Through Adversity: A LitRPG Adventure", "Alexander Wales", series = "Worth the Candle #1")
        val evidence = AbbRecordingEvidence(abb.title, abb.author, listOf("Worth the Candle Through Adversity Book 1 - 01.m4b"))
        val calls = mutableListOf<String>()
        val result = searchDetailCatalogs(abb, true,
            { calls += it; batch(abb, native) }, { error("No unnecessary ABB retry") }, { it.copy(abbEvidence = evidence) })
        assertEquals(listOf("Worth the Candle"), calls)
        val verified = result.books.single { it.sourceId == "audiobookbay" }
        assertTrue(sameDetailWork(verified, native))
        assertEquals(setOf(native.id, verified.id), app.mybooks.ui.matchingDetailOffers(abb, result.books).map { it.id }.toSet())
        assertEquals(abb.title, verified.title)
    }

}
