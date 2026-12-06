package app.mybooks.sources

import app.mybooks.data.Book
import org.junit.Assert.*
import org.junit.Test

class ExploreDialRankingTest {
    private fun book(id: String, description: String = "", tags: List<String> = emptyList(), rating: Double? = null, count: Int? = null) =
        CatalogBook("test", id, id, "Writer $id", description = description, tags = tags,
            goodreadsRating = rating, goodreadsRatingCount = count)

    @Test fun ratingVolumeChangesConfidenceAndUnknownStaysUnknown() {
        assertTrue(ExploreDialRanking.quality(book("large", rating = 4.5, count = 4000))!!.first >
            ExploreDialRanking.quality(book("tiny", rating = 5.0, count = 3))!!.first)
        assertNull(ExploreDialRanking.quality(book("unknown", rating = 5.0)))
    }

    @Test fun farRequiresAffinityAndQualityRatherThanGenreDistanceAlone() {
        val seed = book("seed", "witty space galaxy robot")
        val bridge = book("bridge", "witty historical empire century", rating = 4.6, count = 5000)
        val random = book("random", "historical empire century", rating = 4.9, count = 5000)
        val weak = book("weak", "witty historical empire century", rating = 5.0, count = 2)
        val picks = ExploreDialRanking.rank(listOf(random, weak, bridge), emptyList(), emptyList(), listOf(Taste(seed, "liked")), distance = ExploreDistance.Far)
        assertEquals(listOf("bridge"), picks.map { it.group.book.id })
        assertTrue(picks.single().reason.contains("seed"))
        assertTrue(picks.single().reason.contains("Goodreads"))
    }

    @Test fun dislikesApplyAcrossDistancesAndFreshStart() {
        val seed = book("seed", "witty space galaxy")
        val rejected = book("reject", "witty historical empire", listOf("History"), 4.8, 8000)
        val taste = listOf(Taste(seed, "liked"), Taste(rejected, "disliked"))
        ExploreDistance.entries.forEach { distance ->
            assertTrue(ExploreDialRanking.rank(listOf(rejected), emptyList(), emptyList(), taste, distance = distance).isEmpty())
        }
        assertTrue(ExploreDialRanking.rank(listOf(rejected), emptyList(), emptyList(), taste, freshGenre = "History").isEmpty())
    }

    @Test fun freshStartDoesNotUsePositiveHabits() {
        val candidates = listOf(book("first", tags = listOf("History")), book("second", tags = listOf("History")))
        val a = ExploreDialRanking.rank(candidates, emptyList(), emptyList(), emptyList(), freshGenre = "History")
        val b = ExploreDialRanking.rank(candidates, emptyList(), emptyList(), listOf(Taste(book("seed", "space galaxy robot"), "liked")), freshGenre = "History")
        assertEquals(a, b)
    }

    @Test fun visiblePicksStayStableWhileUnseenPicksRerank() {
        fun pick(id: String) = PersonalPick(groupCatalog(listOf(book(id))).single(), "reason", 1.0)
        val session = ExploreDialSession()
        val a = pick("a"); val b = pick("b"); val c = pick("c")
        assertEquals(listOf(a), session.visible(listOf(a, b, c), limit = 1))
        assertEquals(listOf(a, c), session.visible(listOf(c, b, a), limit = 2))
        assertEquals(listOf(c, b), session.visible(listOf(b, c), setOf(catalogWorkKey(a.group.book)), limit = 2))
    }
    @Test fun fillingSlotsStopsAtTheFirstFreePicksInsteadOfScanningTheWholeRanking() {
        fun pick(id: String) = PersonalPick(groupCatalog(listOf(book(id))).single(), "reason", 1.0)
        val ranked = (1..3000).map { pick("p$it") }
        val checked = mutableListOf<PersonalPick>()
        val session = ExploreDialSession()
        val shown = session.visible(ranked, limit = 6, hidden = { checked += it; it == ranked[1] })
        assertEquals(listOf(0, 2, 3, 4, 5, 6).map(ranked::get), shown)
        // Seven picks reach the new-slot filter, then the final pass re-checks the six displayed.
        assertTrue("hidden() ran ${checked.size} times", checked.size < 20)
    }

    @Test fun excludedPickReturnsToItsOriginalPositionWhenExclusionLifts() {
        fun pick(id: String) = PersonalPick(groupCatalog(listOf(book(id))).single(), "reason", 1.0)
        val session = ExploreDialSession()
        val a = pick("a"); val b = pick("b"); val c = pick("c")
        val excluded = setOf(catalogWorkKey(a.group.book))
        assertEquals(listOf(a, b), session.visible(listOf(a, b, c), limit = 2))
        assertEquals(listOf(b, c), session.visible(listOf(b, c), excluded, limit = 2))
        assertEquals(listOf(a, b), session.visible(listOf(b, c), limit = 2))
        assertEquals(listOf(b, c), session.visible(emptyList(), excluded, limit = 2))
    }

    @Test fun hiddenPickDoesNotOccupyASlotAndReturnsToItsOriginalPosition() {
        fun pick(id: String) = PersonalPick(groupCatalog(listOf(book(id))).single(), "reason", 1.0)
        val session = ExploreDialSession()
        val a = pick("a"); val b = pick("b"); val c = pick("c")
        val ranked = listOf(a, b, c)
        assertEquals(listOf(a, b), session.visible(ranked, limit = 2))
        assertEquals(listOf(b, c), session.visible(ranked, limit = 2, hidden = { it == a }))
        assertEquals(listOf(a, b), session.visible(ranked, limit = 2))

        val initiallyHidden = ExploreDialSession()
        assertEquals(listOf(b, c), initiallyHidden.visible(ranked, limit = 2, hidden = { it == a }))
        assertTrue(initiallyHidden.visible(emptyList(), limit = 2, hidden = { true }).isEmpty())
        assertEquals(listOf(b, c), initiallyHidden.visible(emptyList(), limit = 2))
    }

    @Test fun excludedOnlyRankedPickIsNeverVisible() {
        val a = PersonalPick(groupCatalog(listOf(book("a"))).single(), "reason", 1.0)
        val session = ExploreDialSession()
        val excluded = setOf(catalogWorkKey(a.group.book))
        assertTrue(session.visible(listOf(a), excluded).isEmpty())
        assertEquals(listOf(a), session.visible(listOf(a)))
        assertTrue(session.visible(listOf(a), excluded).isEmpty())
    }

    @Test fun authorDominatedFreshResultsPreferVarietyWithoutDroppingLaterBooks() {
        val dominant = (1..8).map { book("dominant$it", tags = listOf("Fantasy"), rating = 4.9, count = 10000)
            .copy(author = "Dominant Writer", series = "Long Series #$it") }
        val alternatives = (1..5).map { book("alternative$it", tags = listOf("Fantasy"), rating = 4.5, count = 10000) }
        val ranked = ExploreDialRanking.rank(dominant + alternatives, emptyList(), emptyList(), emptyList(), freshGenre = "Fantasy")
        assertEquals(6, ranked.take(6).map { it.group.book.author }.distinct().size)
        assertEquals("Dominant Writer", ranked.first().group.book.author)
        assertEquals(13, ranked.size)
        assertEquals((dominant + alternatives).map(::catalogWorkKey).toSet(), ranked.map { catalogWorkKey(it.group.book) }.toSet())
        val onlyOneWriter = ExploreDialRanking.rank(dominant, emptyList(), emptyList(), emptyList(), freshGenre = "Fantasy")
        assertEquals(8, onlyOneWriter.size)
    }

    @Test fun stepOutRequiresConnectionAndAvoidsFamiliarWriters() {
        val seed = book("seed", "witty space galaxy robot").copy(author = "Known Writer")
        val familiar = book("familiar", "witty space galaxy robot").copy(author = "Known Writer")
        val bridge = book("bridge", "witty space galaxy robot", rating = 4.8, count = 9000)
        val unrelated = book("random", "medical surgical anatomy", rating = 4.9, count = 9000)
        val picks = ExploreDialRanking.rank(listOf(familiar, bridge, unrelated), emptyList(), emptyList(), listOf(Taste(seed, "liked")), distance = ExploreDistance.StepOut)
        assertEquals(listOf("bridge"), picks.map { it.group.book.id })
    }

    @Test fun ownedSourceAndOwnedTitleVariantsNeverReachRecommendations() {
        val owned = CatalogBook("audible", "12", "The Player Who Reached the Top, Book 12", "Rick Scar", series = "The Player Who Reached the Top #12")
        val otherOffer = owned.copy(sourceId = "goodreads", title = "The Player Who Reached the Top: A LitRPG Adventure")
        val saved = Book(id = "local", title = owned.title, author = owned.author, series = owned.series)
        assertTrue(ExploreDialRanking.rank(listOf(otherOffer, book("remote").copy(sourceId = "audible.owned")), listOf(saved), emptyList(), emptyList()).isEmpty())
    }

    @Test fun distancePoolsArePairwiseDisjointForFamiliarThemesAndRatedDetours() {
        val seed = book("seed", "witty space galaxy robot", listOf("Science fiction")).copy(author = "Known Writer")
        val familiar = book("familiar", "witty space galaxy robot", listOf("Science fiction")).copy(author = "Known Writer")
        val step = book("step", "witty space galaxy robot", listOf("Science fiction"), 4.8, 9000)
        val far = book("far", "witty historical empire century", listOf("History"), 4.8, 9000)
        val pools = ExploreDistance.entries.associateWith { distance ->
            ExploreDialRanking.rank(listOf(familiar, step, far), emptyList(), emptyList(), listOf(Taste(seed, "liked")), distance = distance).map { it.group.book.id }.toSet()
        }
        assertEquals(setOf("familiar"), pools[ExploreDistance.Close])
        assertEquals(setOf("step"), pools[ExploreDistance.StepOut])
        assertEquals(setOf("far"), pools[ExploreDistance.Far])
        ExploreDistance.entries.forEach { a -> ExploreDistance.entries.filter { it != a }.forEach { b -> assertTrue(pools.getValue(a).intersect(pools.getValue(b)).isEmpty()) } }
    }
    @Test fun followedAuthorAndSeriesAreCloseWithoutLibraryOrRatingSeeds() {
        val writer = book("writer").copy(author = "Followed Writer")
        val series = book("series").copy(series = "Followed Saga #2")
        val follows = listOf(app.mybooks.data.Follow("author", "Followed Writer"), app.mybooks.data.Follow("series", "Followed Saga"))
        val close = ExploreDialRanking.rank(listOf(writer, series), emptyList(), follows, emptyList())
        assertEquals(setOf("writer", "series"), close.map { it.group.book.id }.toSet())
        assertTrue(ExploreDialRanking.rank(listOf(writer, series), emptyList(), follows, emptyList(), distance = ExploreDistance.StepOut).isEmpty())
    }
    @Test fun reclassifiedPicksLeaveAnExistingLaneSession() {
        val a = PersonalPick(groupCatalog(listOf(book("a"))).single(), "", 1.0)
        val b = PersonalPick(groupCatalog(listOf(book("b"))).single(), "", 1.0)
        val session = ExploreDialSession()
        assertEquals(listOf(a), session.visible(listOf(a), requireRanked = true))
        assertEquals(listOf(b), session.visible(listOf(b), requireRanked = true))
    }

}
