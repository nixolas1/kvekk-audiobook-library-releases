package app.mybooks.recommendations

import app.mybooks.data.Book
import org.junit.Assert.*
import org.junit.Test

class SeriesPicksTest {
    private fun work(
        id: String, title: String = id, authors: List<String> = listOf("Author $id"), asins: Set<String> = emptySet(),
        tags: Set<String> = emptySet(), core: Boolean = true, quality: Double? = 1.0,
    ) = RankableSeries(id, title, authors, asins, tags, core, quality)

    private fun catalog(works: List<RankableSeries>, lists: List<Map<String, Int>> = emptyList()) =
        SeriesCatalog("2026-01-01", "test", works, lists)

    private fun picks(works: List<RankableSeries>, lists: List<Map<String, Int>> = emptyList()) = SeriesPicks(catalog(works, lists))

    private fun book(
        title: String = "Some Book", author: String = "Someone", series: String? = null, sourceId: String? = null,
        sourceBookId: String? = null, lastPlayedAt: Long = 0, finished: Boolean = false, positionMs: Long = 0,
    ) = Book(title = title, author = author, series = series, sourceId = sourceId, sourceBookId = sourceBookId,
        lastPlayedAt = lastPlayedAt, finished = finished, positionMs = positionMs)

    private fun List<SeriesPick>.ids() = map { it.series.id }

    // --- Empty and degenerate data ---

    @Test fun emptyCatalogProducesNoPicksAndDoesNotCrash() {
        val empty = picks(emptyList())
        assertTrue(empty.recommend(emptyMap()).isEmpty())
        assertTrue(empty.recommend(mapOf("missing" to 0, "other" to 5), listOf(book(series = "X"))).isEmpty())
        assertTrue(empty.neighbourWeights(mapOf("a" to 0)).isEmpty())
        assertNull(empty.match(book(series = "X")))
        assertTrue(empty.library(listOf(book())).isEmpty())
        assertEquals(0.0, empty.similarity(work("a", tags = setOf("t:x")), work("b", tags = setOf("t:x"))), 0.0)
    }

    @Test fun catalogWithoutListsOrRanksYieldsFiniteScores() {
        val result = picks(listOf(work("a", quality = 0.9), work("b", quality = 0.1), work("c", quality = null, tags = setOf("t:x"))),
            listOf(emptyMap())).recommend(emptyMap())
        assertEquals(3, result.size)
        assertTrue(result.all { it.score.isFinite() && it.reasons.isNotEmpty() })
        assertEquals("a", result.first().series.id)
    }

    @Test fun unknownIdsAndOutOfRangeTiersInRanksAreIgnored() {
        val result = picks(listOf(work("a"), work("b"))).recommend(mapOf("ghost" to 0, "a" to 9, "b" to -1))
        assertEquals(listOf("a", "b"), result.ids())
    }

    // --- Exclusion ---

    @Test fun rankedSeriesAreExcludedEvenWhenRankedF() {
        val result = picks(listOf(work("s"), work("f"), work("x"))).recommend(mapOf("s" to 0, "f" to 5))
        assertEquals(listOf("x"), result.ids())
    }

    @Test fun startedOrFinishedMatchedLibrarySeriesAreExcluded() {
        val works = listOf(
            work("started", title = "Started Saga", authors = listOf("Ann Author")),
            work("finished", title = "Finished Saga", authors = listOf("Bo Writer")),
            work("fresh", title = "Fresh Saga", authors = listOf("Cy Novelist")),
        )
        val saved = listOf(
            book(series = "Started Saga #1", author = "Ann Author", lastPlayedAt = 5),
            book(series = "Finished Saga #2", author = "Bo Writer", finished = true),
        )
        assertEquals(listOf("fresh"), picks(works).recommend(emptyMap(), saved).ids())
    }

    @Test fun unplayedSavedBookNeitherExcludesNorBoostsMatchedSeries() {
        val works = listOf(work("a", title = "Alpha Saga", authors = listOf("Ann Author"), tags = setOf("t:x")),
            work("b", tags = setOf("t:x"), quality = 0.5))
        val engine = picks(works)
        val saved = listOf(book(series = "Alpha Saga #1", author = "Ann Author"))
        val without = engine.recommend(emptyMap())
        val with = engine.recommend(emptyMap(), saved)
        assertEquals(without.ids(), with.ids())
        assertEquals(without.map { it.score }, with.map { it.score })
        assertTrue("a" in with.ids())
    }

    // --- Library matching ---

    @Test fun audibleOwnedMatchesExactAsinOnly() {
        val engine = picks(listOf(work("a", title = "Alpha", asins = setOf("B000000001")), work("b", title = "Beta", asins = setOf("B000000002"))))
        assertEquals("a", engine.match(book(sourceId = "audible.owned", sourceBookId = "B000000001"))?.id)
        assertEquals("b", engine.match(book(sourceId = "audible", sourceBookId = "B000000002"))?.id)
        assertNull(engine.match(book(sourceId = "audible.owned", sourceBookId = "B000000003")))
        assertNull(engine.match(book(sourceId = "audible.owned", sourceBookId = "b000000001")))
        assertNull("ASIN must come from an Audible source", engine.match(book(sourceId = "librivox", sourceBookId = "B000000001")))
    }

    @Test fun ambiguousAsinDoesNotMatch() {
        val engine = picks(listOf(work("a", asins = setOf("B0SHARED")), work("b", asins = setOf("B0SHARED"))))
        assertNull(engine.match(book(sourceId = "audible.owned", sourceBookId = "B0SHARED")))
    }

    @Test fun authorAndNormalizedSeriesMatchIgnoringCaseArticleAndVolumeSuffix() {
        val engine = picks(listOf(work("a", title = "The Alpha Saga", authors = listOf("Jane Doe"))))
        assertEquals("a", engine.match(book(series = "alpha saga, Book 3", author = "JANE DOE"))?.id)
        assertEquals("a", engine.match(book(series = "The Alpha Saga #1", author = "John Roe & Jane Doe"))?.id)
        assertEquals(mapOf("a" to 2), engine.library(listOf(
            book(series = "Alpha Saga #1", author = "Jane Doe"), book(series = "Alpha Saga #2", author = "Jane Doe"),
            book(series = "Unrelated", author = "Jane Doe"))).mapValues { it.value.size })
    }

    @Test fun wrongAuthorOrMissingSeriesDoesNotMatch() {
        val engine = picks(listOf(work("a", title = "Alpha Saga", authors = listOf("Jane Doe"))))
        assertNull(engine.match(book(series = "Alpha Saga #1", author = "Somebody Else")))
        assertNull(engine.match(book(title = "Alpha Saga", series = null, author = "Jane Doe")))
        assertNull(engine.match(book(series = "Beta Saga #1", author = "Jane Doe")))
    }

    @Test fun sameNameSeriesAreAmbiguousUnlessAuthorSeparatesThem() {
        val engine = picks(listOf(
            work("e1", title = "Echo", authors = listOf("Jane Doe")),
            work("e2", title = "Echo", authors = listOf("Jane Doe", "John Roe")),
            work("e3", title = "Echo", authors = listOf("Sam Poe")),
        ))
        assertNull("two Echo series share Jane Doe", engine.match(book(series = "Echo #1", author = "Jane Doe")))
        assertEquals("e3", engine.match(book(series = "Echo #1", author = "Sam Poe"))?.id)
    }

    // --- Neighbour agreement ---

    private val mine = mapOf("a" to 0, "b" to 1, "c" to 2)

    @Test fun neighbourNeedsAtLeastThreeOrderedPairs() {
        val engine = picks(listOf(work("a"), work("b"), work("c")), listOf(
            mapOf("a" to 1, "b" to 2),                    // 1 pair
            mapOf("a" to 1, "b" to 2, "c" to 2),          // 2 ordered pairs, one tie
            mapOf("a" to 1, "b" to 2, "c" to 3),          // 3 agreeing pairs
        ))
        assertEquals(setOf(2), engine.neighbourWeights(mine).keys)
        assertEquals(3.0 / 13.0, engine.neighbourWeights(mine).getValue(2), 1e-9)
    }

    @Test fun neighbourWithMoreDisagreementThanAgreementIsRejected() {
        val engine = picks(listOf(work("a"), work("b"), work("c")), listOf(
            mapOf("c" to 1, "b" to 2, "a" to 3),          // fully reversed
            mapOf("a" to 1, "b" to 3, "c" to 2),          // 2 agree, 1 disagree
        ))
        assertEquals(setOf(1), engine.neighbourWeights(mine).keys)
        assertEquals(1.0 / 13.0, engine.neighbourWeights(mine).getValue(1), 1e-9)
    }

    @Test fun tiedAndSparseRanksNeverProduceNaN() {
        val works = listOf(work("a"), work("b"), work("c"), work("x"), work("y"))
        val lists = listOf(
            mapOf("a" to 1, "b" to 1, "c" to 1, "x" to 1),
            mapOf("a" to 1, "b" to 2, "c" to 3, "x" to 4),
            mapOf("a" to 5),
            emptyMap(),
        )
        val engine = picks(works, lists)
        val allTied = mapOf("a" to 2, "b" to 2, "c" to 2)
        assertTrue(engine.neighbourWeights(allTied).isEmpty())
        for (ranks in listOf(allTied, mine, mapOf("a" to 0), emptyMap())) {
            val result = engine.recommend(ranks)
            assertTrue(result.all { it.score.isFinite() })
            assertTrue(engine.neighbourWeights(ranks).values.all { it.isFinite() && it > 0.0 })
        }
        // A list whose entries all tie has a single occupied tier and cannot contribute a position.
        val tiedList = picks(works, listOf(mapOf("a" to 1, "b" to 1, "c" to 1, "x" to 1, "y" to 1)))
        assertTrue(tiedList.recommend(mine).all { it.score.isFinite() })
    }

    @Test fun agreeingNeighbourListLiftsSeriesItPlacesHigherAndExplainsWhy() {
        val works = listOf("a", "b", "c", "x", "y").map { work(it) }
        val agreeing = picks(works, listOf(mapOf("a" to 1, "b" to 2, "c" to 3, "y" to 4, "x" to 5))).recommend(mine)
        assertEquals(listOf("y", "x"), agreeing.ids())
        assertTrue(agreeing[0].score > agreeing[1].score)
        assertTrue(agreeing[0].reasons.any { "list agrees" in it })

        val disagreeing = picks(works, listOf(mapOf("c" to 1, "b" to 2, "a" to 3, "y" to 4, "x" to 5))).recommend(mine)
        assertEquals("no neighbour, so the two tie and fall back to id order", listOf("x", "y"), disagreeing.ids())
        assertEquals(disagreeing[0].score, disagreeing[1].score, 0.0)
    }

    // --- Tags ---

    private val dragons = setOf("theme:dragons", "theme:war")
    private val cozy = setOf("theme:cozy", "theme:baking")

    @Test fun likedSeedTagsRaiseSimilarSeriesAndExplainSharedTags() {
        val works = listOf(work("seed", title = "Seed Title", tags = dragons),
            work("z-close", tags = dragons), work("a-far", tags = cozy))
        val result = picks(works).recommend(mapOf("seed" to 0))
        assertEquals(listOf("z-close", "a-far"), result.ids())
        val reasons = result.first().reasons.joinToString(" | ")
        assertTrue(reasons, "Like Seed Title" in reasons && "dragons" in reasons && "war" in reasons)
        assertTrue(result.last().reasons.none { it.startsWith("Like ") })
    }

    @Test fun dislikedSeedTagsLowerSimilarSeries() {
        val works = listOf(work("seed", tags = dragons), work("a-close", tags = dragons), work("z-far", tags = cozy))
        val result = picks(works).recommend(mapOf("seed" to 5))
        assertEquals(listOf("z-far", "a-close"), result.ids())
        assertTrue(result.first().score > result.last().score)
        assertTrue(result.all { r -> r.reasons.none { it.startsWith("Like ") } })
    }

    @Test fun likedTierOutweighsMilderTier() {
        val works = listOf(work("seed", tags = dragons), work("x", tags = dragons))
        val s = picks(works).recommend(mapOf("seed" to 0)).single().score
        val c = picks(works).recommend(mapOf("seed" to 2)).single().score
        val d = picks(works).recommend(mapOf("seed" to 3)).single().score
        assertTrue(s > c)
        assertTrue(c > d)
    }

    // --- Determinism ---

    @Test fun equalScoresOrderByIdRegardlessOfCatalogOrder() {
        val ids = listOf("c", "a", "b")
        val forward = picks(ids.map { work(it) }).recommend(emptyMap())
        val backward = picks(ids.reversed().map { work(it) }).recommend(emptyMap())
        assertEquals(listOf("a", "b", "c"), forward.ids())
        assertEquals(forward.ids(), backward.ids())
        assertEquals(forward.ids(), picks(ids.map { work(it) }).recommend(emptyMap()).ids())
    }

    // --- Mainstream (core) filtering ---

    @Test fun nonCoreSeriesAreNeverRecommendedButRankedOnesSeedRatings() {
        val works = listOf(work("seed", tags = dragons, core = false), work("hidden", core = false),
            work("a-close", tags = cozy), work("z-match", tags = dragons))
        val engine = picks(works)
        assertEquals(listOf("a-close", "z-match"), engine.recommend(emptyMap()).ids().sorted())
        val seeded = engine.recommend(mapOf("seed" to 0))
        assertEquals(listOf("z-match", "a-close"), seeded.ids())
        assertTrue("hidden" !in seeded.ids() && "seed" !in seeded.ids())
        assertTrue(seeded.first().reasons.any { "Like seed" in it })
    }

    // --- Browse and community rows ---

    private fun browseEngine() = picks(listOf(
        work("a", title = "Alpha Saga", authors = listOf("Jane Doe")),
        work("b", title = "Beta Saga", authors = listOf("Sam Poe")),
        work("c", title = "The Gamma Cycle", authors = listOf("Jane Doe")),
        work("d", title = "Delta", authors = listOf("Ann Author")),
    ), listOf(mapOf("b" to 1, "c" to 2), mapOf("b" to 1, "a" to 2), mapOf("c" to 1)))

    @Test fun browseOrdersByPopularityThenTitle() {
        // appearances: b=2, c=2, a=1, d=0
        assertEquals(listOf("b", "c", "a", "d"), browseEngine().browse(emptyMap()).ids())
        assertTrue(browseEngine().browse(emptyMap()).all { it.score == 0.0 && it.reasons.isEmpty() })
    }

    @Test fun browseFiltersByNormalizedTitleAndAuthorSubstring() {
        val engine = browseEngine()
        assertEquals(listOf("b", "a"), engine.browse(emptyMap(), "SAGA").ids())
        assertEquals(listOf("c", "a"), engine.browse(emptyMap(), "jane doe").ids())
        assertEquals("leading article is dropped like the screen's discoveryName", listOf("c"), engine.browse(emptyMap(), "the gamma").ids())
        assertEquals(engine.browse(emptyMap()).ids(), engine.browse(emptyMap(), "   ").ids())
        assertTrue(engine.browse(emptyMap(), "nothing matches").isEmpty())
    }

    @Test fun browseRestrictsToLibraryIdsAndMyTiersWithTierFirst() {
        val engine = browseEngine()
        assertEquals(listOf("c", "a"), engine.browse(emptyMap(), libraryIds = setOf("a", "c")).ids())
        val ranks = mapOf("a" to 0, "b" to 3, "c" to 0, "ghost" to 1)
        assertEquals("ranked ignored unless myTiers", 4, engine.browse(ranks).size)
        assertEquals(listOf("c", "a", "b"), engine.browse(ranks, myTiers = true).ids())
        assertEquals(listOf("a"), engine.browse(ranks, "alpha", libraryIds = setOf("a", "b"), myTiers = true).ids())
    }

    @Test fun communityRowsAreTopHundredByQualityWithExistingReasons() {
        val works = (1..120).map { work("w%03d".format(it), quality = it / 200.0) } + work("none", quality = null)
        val rows = picks(works).communityRows
        assertEquals(100, rows.size)
        assertEquals("w120", rows.first().series.id)
        assertEquals(listOf("#1 in the community snapshot"), rows.first().reasons)
        assertEquals(listOf("#100 in the community snapshot"), rows.last().reasons)
    }

    // --- recommendExcluding ---

    @Test fun recommendExcludingMatchesRecommendWithSavedListened() {
        val works = listOf(
            work("started", title = "Started Saga", authors = listOf("Ann Author"), tags = dragons),
            work("seed", tags = dragons), work("close", tags = dragons + cozy), work("far", tags = cozy),
            work("a", tags = setOf("theme:war")), work("b", quality = null),
        )
        val engine = picks(works, listOf(mapOf("seed" to 1, "a" to 2, "close" to 3, "far" to 4, "started" to 5)))
        val saved = listOf(book(series = "Started Saga #1", author = "Ann Author", lastPlayedAt = 5),
            book(series = "Far", author = "Author far"))
        val ranks = mapOf("seed" to 0, "a" to 5)
        val viaSaved = engine.recommend(ranks, saved)
        val listened = saved.filter(app.mybooks.sources.PersonalDiscovery::hasListened).mapNotNull(engine::match).map { it.id }.toSet()
        assertEquals(setOf("started"), listened)
        val direct = engine.recommendExcluding(ranks, listened)
        assertEquals(viaSaved, direct)
        assertTrue("started" !in direct.ids())
        assertEquals(engine.recommend(ranks), engine.recommendExcluding(ranks, emptySet()))
    }

    @Test fun ambiguousAsinFallbackStillMatchesBySeriesAndAuthorForListened() {
        val engine = picks(listOf(work("a", title = "Alpha Saga", authors = listOf("Jane Doe"), asins = setOf("B0SHARED")),
            work("b", asins = setOf("B0SHARED")), work("c")))
        val saved = listOf(book(series = "Alpha Saga #1", author = "Jane Doe", sourceId = "audible.owned", sourceBookId = "B0SHARED", lastPlayedAt = 1))
        assertEquals("a", engine.match(saved.single())?.id)
        assertEquals(listOf("b", "c"), engine.recommend(emptyMap(), saved).ids())
        assertEquals(engine.recommend(emptyMap(), saved), engine.recommendExcluding(emptyMap(), setOf("a")))
    }
}
