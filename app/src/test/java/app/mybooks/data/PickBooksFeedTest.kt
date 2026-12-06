package app.mybooks.data

import app.mybooks.sources.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PickBooksFeedTest {
    private fun book(id: String, author: String = "Author $id", tags: List<String> = emptyList()) = CatalogBook("goodreads", id, "Book $id", author, tags = tags)
    private val enabled = setOf("goodreads")
    @Test fun expandsSuccessiveRecommendationFrontiersBeyondOneHundredEightyWorks() = runBlocking {
        var calls = 0
        val feed = PickBooksFeed(PickFeedProvider { request, _, _ ->
            calls++
            val prefix = request.seed?.id ?: request.key
            PickFeedBatch((1..30).map { book("$prefix-$it") })
        })
        feed.configure(listOf(book("liked")), emptyList(), enabled, "scope")
        val observed = linkedSetOf<String>()
        repeat(20) {
            feed.nextPage()
            val state = feed.state.value
            observed += state.books.map(::catalogWorkKey)
            feed.markViewed(state.books.size)
        }
        assertTrue("Frontier must continue beyond old global cap", observed.size > 180)
        assertTrue(calls > 12)
        assertEquals(feed.state.value.books.size, feed.state.value.books.distinctBy(::catalogWorkKey).size)
    }
    @Test fun lateOldResponseUsesCurrentLikesAndPreservesViewedPrefix() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val oldSeed = book("old")
        val newSeed = book("new")
        val oldResult = book("old-result")
        val newResult = book("new-result")
        val feed = PickBooksFeed(PickFeedProvider { request, _, _ ->
            when (request.seed?.id) {
                "old" -> { entered.complete(Unit); release.await(); PickFeedBatch(listOf(oldResult)) }
                "new" -> PickFeedBatch(listOf(newResult))
                else -> PickFeedBatch(emptyList())
            }
        })
        feed.configure(listOf(oldSeed), listOf(book("seen")), enabled, "scope")
        feed.markViewed(1)
        val fixed = feed.state.value.books.first()
        val pending = async { feed.nextPage() }
        entered.await()
        feed.configure(listOf(newSeed), emptyList(), enabled, "scope")
        release.complete(Unit); pending.await()
        assertEquals(fixed, feed.state.value.books.first())
        assertTrue(feed.state.value.books.indexOf(newResult) < feed.state.value.books.indexOf(oldResult))
        assertFalse(feed.state.value.reasons[catalogWorkKey(oldResult)].orEmpty().contains("matches"))
    }
    @Test fun multipleLikesAccumulateSupportAndUnlikingRemovesIt() = runBlocking {
        val one = book("one"); val two = book("two"); val shared = book("shared"); val single = book("single")
        val feed = PickBooksFeed(PickFeedProvider { request, _, _ ->
            PickFeedBatch(when (request.seed?.id) { "one" -> listOf(single, shared); "two" -> listOf(shared); else -> emptyList() })
        })
        feed.configure(listOf(one, two), emptyList(), enabled, "scope")
        feed.nextPage()
        assertTrue(feed.state.value.reasons[catalogWorkKey(shared)].orEmpty().contains("2 books"))
        feed.configure(listOf(one), emptyList(), enabled, "scope")
        assertFalse(feed.state.value.reasons[catalogWorkKey(shared)].orEmpty().contains("2 books"))
    }
    @Test fun exhaustedFrontierDoesNotCallProviderAgainAndExplicitRetryWorks() = runBlocking {
        var calls = 0
        var fail = true
        val feed = PickBooksFeed(PickFeedProvider { _, _, _ -> calls++; PickFeedBatch(emptyList(), if (fail) "Offline" else null, fail) })
        feed.configure(emptyList(), emptyList(), enabled, "scope")
        repeat(5) { feed.nextPage() }
        assertTrue(feed.state.value.exhausted)
        assertTrue(feed.state.value.canRetry)
        val done = calls
        repeat(3) { feed.nextPage() }
        assertEquals(done, calls)
        fail = false; feed.nextPage(retry = true)
        assertTrue(calls > done)
    }
    @Test fun changedSourceScopeRejectsInFlightResultsAndAllOffDoesNoNetwork() = runBlocking {
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        var calls = 0
        val feed = PickBooksFeed(PickFeedProvider { _, _, _ -> calls++; entered.complete(Unit); release.await(); PickFeedBatch(listOf(book("stale"))) })
        feed.configure(emptyList(), emptyList(), enabled, "scope")
        val pending = async { feed.nextPage() }; entered.await()
        feed.configure(emptyList(), emptyList(), emptySet(), "off")
        release.complete(Unit); pending.await()
        assertFalse(feed.state.value.books.any { it.id == "stale" })
        val before = calls; feed.nextPage(); assertEquals(before, calls)
        assertTrue(feed.state.value.exhausted)
    }
    @Test fun hiddenWorksStayOutOfUnseenTailAndStarterCoversRespectEnabledSource() {
        val hidden = book("hidden")
        val feed = PickBooksFeed(PickFeedProvider { _, _, _ -> PickFeedBatch(emptyList()) })
        feed.configure(emptyList(), listOf(hidden), emptySet(), "off", setOf(catalogWorkKey(hidden)))
        assertFalse(feed.state.value.books.contains(hidden))
        assertTrue(feed.state.value.books.all { it.coverUrl == null })
        feed.configure(emptyList(), emptyList(), setOf("org.openlibrary.metadata"), "covers")
        assertTrue(feed.state.value.books.all { it.coverUrl?.endsWith("default=false") == true })
    }
    @Test fun localBooksKeepPagingWhenAllSourcesAreOff() = runBlocking {
        var calls = 0
        val feed = PickBooksFeed(PickFeedProvider { _, _, _ -> calls++; PickFeedBatch(emptyList()) })
        feed.configure(emptyList(), (1..80).map { book("local-$it") }, emptySet(), "off")
        repeat(6) { feed.markViewed(feed.state.value.books.size); feed.nextPage() }
        assertEquals(88, feed.state.value.books.size)
        assertTrue(feed.state.value.exhausted)
        assertEquals(0, calls)
    }
    @Test fun aNewLikeOverridesQueuedExplorationAndTwoSeedEvidenceSurvives() = runBlocking {
        val calls = mutableListOf<String>()
        val feed = PickBooksFeed(PickFeedProvider { request, _, _ -> calls += request.seed?.id ?: request.key; PickFeedBatch(emptyList()) })
        feed.configure(emptyList(), emptyList(), enabled, "scope")
        feed.configure(listOf(book("first")), emptyList(), enabled, "scope")
        feed.configure(listOf(book("first"), book("newest")), emptyList(), enabled, "scope")
        feed.nextPage()
        assertEquals("newest", calls.first())
        assertEquals("first", calls[1])
    }
    @Test fun freezingVisibleBooksDoesNotWaitForWorkerRerankLock() {
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        var block = false
        val feed = PickBooksFeed(PickFeedProvider { _, _, _ -> PickFeedBatch(emptyList()) }, onPreferencesChanged = {
            if (block) { entered.countDown(); check(release.await(5, java.util.concurrent.TimeUnit.SECONDS)) }
        })
        val candidates = (1..30).map { book("candidate-$it") }
        feed.configure(emptyList(), candidates, enabled, "scope")
        val initial = feed.state.value.books.take(6)
        block = true
        val executor = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val scoring = executor.submit { feed.configure(listOf(book("new-like")), candidates, enabled, "scope") }
            assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
            val freeze = executor.submit { feed.markViewed(6) }
            freeze.get(1, java.util.concurrent.TimeUnit.SECONDS)
            release.countDown()
            scoring.get(3, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(initial, feed.state.value.books.take(6))
        } finally { release.countDown(); executor.shutdownNow() }
    }

    @Test fun privateFeedUsesRandomCatalogWithoutKnownBooksOrPersonalProviderSeeds() = runBlocking {
        val calls = mutableListOf<PickFeedRequest>()
        var preferenceWrites = 0
        val feed = PickBooksFeed(PickFeedProvider { request, _, _ ->
            calls += request
            PickFeedBatch((1..12).map { book("public-${request.key}-$it") })
        }, onPreferencesChanged = { preferenceWrites++ }, randomStart = kotlin.random.Random(7), privateSession = true)
        val privateLike = book("private-like", tags = listOf("secret personal query"))
        val known = book("personal-known")
        feed.configure(listOf(privateLike), listOf(known), enabled + "librarything", "private")
        repeat(4) { feed.markViewed(feed.state.value.books.size); feed.nextPage() }
        assertTrue("An empty public seed pool must still browse catalogs", calls.isNotEmpty())
        assertTrue(calls.all { it.kind in setOf("topics", "search") && it.seed == null && it.seeds.isEmpty() })
        assertFalse(calls.any { it.query == "secret personal query" })
        assertFalse(feed.state.value.books.any { it.id == known.id })
        assertTrue(feed.state.value.books.any { it.id.startsWith("public-") })
        assertEquals("Private likes must not invoke preference/notification writers", 0, preferenceWrites)
    }

    @Test fun privateFeedRandomizesFreshStartsAndKeepsViewedCardsStableAfterRating() {
        fun fresh(seed: Int) = PickBooksFeed(PickFeedProvider { _, _, _ -> PickFeedBatch(emptyList()) },
            randomStart = kotlin.random.Random(seed), privateSession = true).apply {
            configure(emptyList(), emptyList(), emptySet(), "private")
        }
        val first = fresh(1)
        val second = fresh(2)
        assertEquals(PickBooksFeed.starterBooks().toSet(), first.state.value.books.toSet())
        assertNotEquals(first.state.value.books, second.state.value.books)
        val viewed = first.state.value.books.take(3)
        first.markViewed(3)
        first.configure(listOf(viewed.first()), emptyList(), emptySet(), "private")
        assertEquals(viewed, first.state.value.books.take(3))
    }

}
