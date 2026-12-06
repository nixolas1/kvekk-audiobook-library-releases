package app.mybooks.data

import app.mybooks.recommendations.*
import app.mybooks.sources.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LitRpgPickFeedTest {
    private val index = SeriesPicks(SeriesCatalog("fixture", "signed-fixture-v1", listOf(
        RankableSeries("seed", "Known Seed", listOf("Seed Writer"), asins = setOf("SEED1"), tags = setOf("combat"), quality = .8),
        RankableSeries("other", "Other Seed", listOf("Other Writer"), asins = setOf("OTHER1"), tags = setOf("strategy"), quality = .8),
        RankableSeries("combat", "Combat Series", listOf("Combat Writer"), tags = setOf("combat"), quality = .9),
        RankableSeries("strategy", "Strategy Series", listOf("Strategy Writer"), tags = setOf("strategy"), quality = .9),
    ), emptyList()))
    private val liked = CatalogBook("audible", "SEED1", "Real Seed Book", "Seed Writer")
    private val combat = CatalogBook("audible", "COMBAT1", "Real Combat Book", "Combat Writer", series = "Combat Series #1")
    private val strategy = CatalogBook("audible", "STRATEGY1", "Real Strategy Book", "Strategy Writer", series = "Strategy Series #1")

    @Test fun currentLikesOverrideConflictingLegacyTierWithoutMigratingOrRewritingIt() {
        val legacy = mapOf("seed" to 5, "other" to 0)
        val context = LitRpgPickContext(index, legacy)
        assertEquals(mapOf("seed" to 1, "other" to 0), derivedLitRpgRanks(context, listOf(liked)))
        assertEquals(mapOf("seed" to 5, "other" to 0), legacy)
        assertEquals(legacy, derivedLitRpgRanks(context, emptyList()))
        assertEquals(0, derivedLitRpgRanks(context.copy(ranks = mapOf("seed" to 0)), listOf(liked))["seed"])
        val first = litRpgFeedRequests(context, listOf(liked), listOf(combat))
        assertEquals(first, litRpgFeedRequests(context, listOf(liked, liked), listOf(combat)))
        assertEquals(first.map { it.key }.distinct().size, first.size)
    }
    @Test fun legacyScoringNegativeTiersAndListenedExclusionsRemainNative() {
        val legacy = mapOf("seed" to 0, "other" to 5)
        val context = LitRpgPickContext(index, legacy, setOf("strategy"))
        assertEquals(index.recommendExcluding(legacy, setOf("strategy")).take(12), litRpgFeedPicks(context, emptyList()))
        assertFalse(litRpgFeedPicks(context, emptyList()).any { it.series.id == "strategy" })
        assertEquals("combat", litRpgFeedPicks(context, emptyList()).first().series.id)
        assertEquals(emptyMap<String, Int>(), derivedLitRpgRanks(context.copy(ranks = emptyMap()), emptyList()))
    }
    @Test fun ambiguousSeriesNamesDoNotBecomePositiveSeeds() {
        val ambiguous = SeriesPicks(SeriesCatalog("fixture", "v1", listOf(
            RankableSeries("a", "Shared", listOf("Same Writer")), RankableSeries("b", "Shared", listOf("Same Writer"))), emptyList()))
        val book = CatalogBook("other", "id", "Actual book", "Same Writer", series = "Shared #1")
        assertNull(matchedLitRpgSeries(ambiguous, book))
        assertTrue(derivedLitRpgRanks(LitRpgPickContext(ambiguous, emptyMap()), listOf(book)).isEmpty())
    }
    @Test fun resolvesOnlyVerifiedBooksAndKnownRecordingsWorkOffline() = runBlocking {
        var searches = 0
        val adapter = LitRpgPickFeedProvider({ index }) { searches++; error("Offline") }
        val request = litRpgFeedRequests(LitRpgPickContext(index, mapOf("seed" to 0)), emptyList(), listOf(combat)).first { it.query == "combat" }
        val result = adapter.load(request)
        assertEquals(listOf(combat), result.books)
        assertEquals(0, searches)
        assertTrue(result.supportByWork.isEmpty())
        val absent = LitRpgPickFeedProvider({ null }) { searches++; error("No request permitted") }
        assertTrue(absent.load(request).books.isEmpty())
        assertEquals(0, searches)
        val unrelated = LitRpgPickFeedProvider({ index }) { CatalogSearchBatch(listOf(strategy.copy(series = null)), emptyMap(), 1) }
        assertTrue(unrelated.load(request.copy(seed = null)).books.isEmpty())
    }
    @Test fun aggregateConflictingSeedsNeverClaimDirectMultiBookSupportAndViewedPrefixStays() = runBlocking {
        val secondLike = CatalogBook("audible", "OTHER1", "Real Other Book", "Other Writer")
        val likes = listOf(liked, secondLike)
        val context = LitRpgPickContext(index, emptyMap())
        val adapter = LitRpgPickFeedProvider({ index }) { CatalogSearchBatch(listOf(combat, strategy), emptyMap(), 1) }
        val requests = mutableListOf<PickFeedRequest>()
        val feed = PickBooksFeed(PickFeedProvider { request, _, _ ->
            requests += request
            if (request.kind == "litrpg") adapter.load(request) else PickFeedBatch(emptyList())
        })
        feed.configure(likes, emptyList(), setOf("audible"), "fixture", litRpg = context)
        feed.nextPage()
        assertTrue(feed.state.value.books.any { it.id == combat.id })
        val reason = feed.state.value.reasons.getValue(catalogWorkKey(combat))
        assertTrue(reason.startsWith("LitRPG"))
        assertFalse(reason.contains("matches 2 books"))
        requests.filter { it.kind == "litrpg" }.forEach { assertTrue(adapter.load(it).supportByWork.isEmpty()) }
        val prefix = feed.state.value.books.take(2)
        feed.markViewed(2)
        feed.configure(listOf(liked), emptyList(), setOf("audible"), "fixture", litRpg = context)
        feed.nextPage()
        assertEquals(prefix, feed.state.value.books.take(2))
    }
    @Test fun absentCatalogNeverQueuesLitRpgRequests() = runBlocking {
        val requests = mutableListOf<PickFeedRequest>()
        val feed = PickBooksFeed(PickFeedProvider { request, _, _ -> requests += request; PickFeedBatch(emptyList()) })
        feed.configure(listOf(liked), emptyList(), setOf("audible"), "fixture")
        feed.nextPage()
        assertTrue(requests.none { it.kind == "litrpg" })
    }
}
