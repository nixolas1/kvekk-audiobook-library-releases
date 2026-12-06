package app.mybooks

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.sources.*
import app.mybooks.ui.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File

/** Isolated emulator fixture: actual Explore entry, persisted likes/interest, no provider IO. */
class PickBooksJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val source = SourceInfo("pick-qa", "Sample catalog", "", false)
    private var fixtures = emptyList<CatalogBook>()
    private var measuredFrames: android.view.Choreographer.FrameCallback? = null
    private val interests get() = InterestedRepository.get(app)
    @Before fun setup() {
        assumeTrue(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa"))
        fun art(name: String): String {
            val file = File(app.cacheDir, "pick-books-$name")
            InstrumentationRegistry.getInstrumentation().context.assets.open("release-fixtures/$name").use { input -> file.outputStream().use { input.copyTo(it) } }
            return file.toURI().toString()
        }
        val covers = listOf(art("wave.jpg"), art("almond.jpg"))
        fixtures = (1..24).map { n -> CatalogBook("pick-qa", "sample-$n", "Sample · ${if (n % 2 == 0) "Glass Orchard" else "Harbour of Stars"} $n",
            "Sample Author $n", coverUrl = covers[n % 2], tags = listOf(if (n % 2 == 0) "Fantasy" else "Science fiction")) }
        cleanup()
        runBlocking { app.library.dao.save(Book(id = "pick-qa-listened", title = "Sample · Already listened", author = "Sample Reader", sourceId = "pick-qa-listened", finished = true, coverUrl = covers[0])) }
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
    }
    @After fun cleanup() {
        measuredFrames?.let { callback -> compose.runOnUiThread { android.view.Choreographer.getInstance().removeFrameCallback(callback) } }; measuredFrames = null
        if (app.packageName !in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa")) return
        if (app.packageName == "app.mybooks.dialqa") {
            compose.waitUntil(5_000) { app.discovery.finishedRatings.state.value.overrides.values.none { it.pending } }
            app.discovery.finishedRatings.dismissNotice()
        }
        runBlocking {
            fixtures.forEach { app.library.dao.clearFeedback(catalogWorkKey(it)) }
            interests.books.value.filter { it.sourceId == "pick-qa" }.forEach { interests.toggle(it) }
            app.library.dao.allBooks().filter { it.sourceId?.startsWith("pick-qa") == true }.forEach { app.library.dao.removeBook(it) }
            app.library.dao.clearFeedback(catalogWorkKey(CatalogBook("pick-qa-listened", "listened", "Sample · Already listened", "Sample Reader")))
        }
    }
    private fun awaitText(text: String) {
        try { compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (failure: Throwable) {
            File(app.getExternalFilesDir(null), "pick-books-missing-text-tree.txt").writeText(compose.onRoot(useUnmergedTree = true).printToString())
            capture("missing-text")
            throw failure
        }
    }
    private fun cover(book: CatalogBook): SemanticsNodeInteraction {
        val tag = pickCoverTag(book)
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        } catch (failure: Throwable) {
            File(app.getExternalFilesDir(null), "pick-books-missing-cover-tree.txt").writeText(compose.onRoot(useUnmergedTree = true).printToString())
            capture("missing-cover")
            throw failure
        }
        return compose.onNodeWithTag(tag).assertHasClickAction()
    }
    private fun capture(name: String) = DesignCapture.capture(compose, "pick-books-$name", isRoot(), name,
        ThemeMode.LIGHT, fixtureCase = "explore-dial", captureScope = "full-screen")
    @Test fun actualLibraryBookmarkIsIndependentFromInterestedAndRating() {
        val ownedCatalog = fixtures[0]
        val interestedCatalog = fixtures[1]
        val owned = Book(id = "pick-qa-owned-unfinished", title = ownedCatalog.title, author = ownedCatalog.author,
            sourceId = ownedCatalog.sourceId, sourceBookId = ownedCatalog.id, coverUrl = ownedCatalog.coverUrl,
            finished = false, positionMs = 1234, tracks = listOf(AudioTrack("file:///sample-owned-original.m4b", "Sample original", managed = false)))
        runBlocking { app.library.dao.save(owned); interests.toggle(interestedCatalog) }
        val session = PickBooksSession("Sample owned and Interested states · offline fixture").also {
            it.feed = PickBooksFeed(PickFeedProvider { _, _, _ -> PickFeedBatch(fixtures) }, pageSize = 24)
        }
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            PickBooksScreen(app, listOf(source), emptyList(), fixtures, emptyList(), session, {}, {},
                loadTopics = { BrowseTopicsBatch(emptyList(), emptyMap()) }, loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) },
                loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) })
        } } }
        fun libraryMarker(book: CatalogBook) = compose.onNodeWithTag("pick-library:${catalogWorkKey(book)}", useUnmergedTree = true)
        cover(ownedCatalog).assertExists()
        libraryMarker(ownedCatalog).assertIsDisplayed()
        libraryMarker(interestedCatalog).assertDoesNotExist()
        cover(ownedCatalog).performClick()
        awaitText("Saved as Finished · liked")
        libraryMarker(ownedCatalog).assertIsDisplayed()
        cover(ownedCatalog).assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "Finished, liked"))
        capture("library-bookmark-and-heart")
        cover(ownedCatalog).performClick()
        awaitText("Rating cleared")
        compose.waitUntil(5_000) { runBlocking { app.library.dao.book(owned.id) }?.finished == false }
        val kept = runBlocking { app.library.dao.book(owned.id) }!!
        assertEquals(1234L, kept.positionMs)
        assertEquals(owned.tracks, kept.tracks)
        libraryMarker(ownedCatalog).assertIsDisplayed()
        runBlocking { app.library.add(Book(id = "pick-qa-interested-added", title = interestedCatalog.title, author = interestedCatalog.author,
            sourceId = interestedCatalog.sourceId, sourceBookId = interestedCatalog.id)) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("pick-library:${catalogWorkKey(interestedCatalog)}", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        libraryMarker(interestedCatalog).assertIsDisplayed()
        runBlocking { app.library.dao.allBooks().filter { it.sourceId == interestedCatalog.sourceId && it.sourceBookId == interestedCatalog.id }.forEach { app.library.dao.removeBook(it) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("pick-library:${catalogWorkKey(interestedCatalog)}", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        assertTrue(interests.books.value.any { catalogWorkKey(it) == catalogWorkKey(interestedCatalog) })
        assertTrue(runBlocking { app.library.dao.allFeedback() }.none { it.workKey == catalogWorkKey(interestedCatalog) })
    }
    @Test fun ratedBooksLeadToCompleteRecommendationsAndReturnToSameGrid() {
        val longTitle = "Sample · An Unabridged Journey Beyond the Last Familiar Shore and Back Again"
        val detailed = fixtures.first().copy(title = longTitle, narrator = "Sample Narrator", tags = listOf("Fantasy", "Adventure"),
            audibleRating = 4.9, audibleRatingCount = 1234, releaseDate = java.time.LocalDate.now().minusDays(4).toString())
        fixtures = listOf(detailed) + fixtures.drop(1)
        val session = PickBooksSession("Sample recommendation catalog · offline artwork").also {
            it.feed = PickBooksFeed(PickFeedProvider { _, _, _ -> PickFeedBatch(fixtures) }, pageSize = 24)
        }
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            PickBooksScreen(app, listOf(source), emptyList(), fixtures, emptyList(), session, {}, {},
                loadTopics = { BrowseTopicsBatch(emptyList(), emptyMap()) },
                loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) },
                loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) })
        } } }
        val seed = fixtures[1]
        cover(seed).performClick()
        awaitText("Saved as Finished · liked")
        val index = session.grid.firstVisibleItemIndex
        val offset = session.grid.firstVisibleItemScrollOffset
        val beforeBooks = runBlocking { app.library.dao.allBooks() }.map { it.id }.toSet()
        val beforeTaste = runBlocking { app.library.dao.allFeedback() }.map { it.workKey to it.verdict }.toSet()
        compose.onNodeWithText("See recommendations").performClick()
        awaitText("Your recommendations")
        awaitText(longTitle)
        assertEquals(beforeBooks, runBlocking { app.library.dao.allBooks() }.map { it.id }.toSet())
        assertEquals(beforeTaste, runBlocking { app.library.dao.allFeedback() }.map { it.workKey to it.verdict }.toSet())
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNodeWithText(longTitle).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue("Recommendation title must be rendered in full", layouts.isNotEmpty() && layouts.none { it.hasVisualOverflow })
        DesignCapture.capture(compose, "recommendations-long-title", hasText(longTitle), "full-title recommendation list with sample recording evidence", ThemeMode.LIGHT, "rated-recommendations")
        compose.onNode(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)).performScrollToNode(hasText("Narrated by Sample Narrator"))
        compose.onNodeWithText("Narrated by Sample Narrator").assertIsDisplayed()
        compose.onNodeWithText("Fantasy · Adventure").assertExists()
        compose.onNode(hasText("Audible 4.9", substring = true) and hasText(java.text.NumberFormat.getIntegerInstance().format(1234) + " ratings", substring = true)).assertExists()
        compose.onNodeWithText("Released " + java.time.LocalDate.now().minusDays(4).format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy"))).assertExists()
        DesignCapture.capture(compose, "recommendations-recording-facts", hasText("Narrated by Sample Narrator"), "sample narrator, tags, attributed rating count and recording date", ThemeMode.LIGHT, "rated-recommendations")
        DesignCapture.pressBack()
        awaitText("See recommendations")
        assertEquals(index, session.grid.firstVisibleItemIndex)
        assertEquals(offset, session.grid.firstVisibleItemScrollOffset)
        compose.onNodeWithText("See recommendations").performClick()
        awaitText("Your recommendations")
        compose.onNode(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)).performScrollToIndex(0)
        compose.onNodeWithText("Rate more").performClick()
        awaitText("See recommendations")
    }
    @Test fun populatedRateGridRendersTapWithoutJumpAndKeepsRapidFinalChoice() {
        val session = PickBooksSession("Sample populated rate feed · offline artwork").also {
            it.feed = PickBooksFeed(PickFeedProvider { _, _, _ -> PickFeedBatch(fixtures) }, pageSize = 24)
        }
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            PickBooksScreen(app, listOf(source), emptyList(), fixtures, emptyList(), session, {}, {})
        } } }
        cover(fixtures.first()).assertExists()
        compose.onNodeWithTag("pick-books-grid").performScrollToIndex(6)
        compose.waitForIdle()
        val visibleKeys = session.grid.layoutInfo.visibleItemsInfo.map { it.key }
        val book = fixtures.first { candidate ->
            catalogWorkKey(candidate) in visibleKeys && compose.onAllNodesWithTag(pickCoverTag(candidate)).fetchSemanticsNodes().any { it.boundsInRoot.top >= 150f && it.boundsInRoot.bottom <= 2200f }
        }
        val index = session.grid.firstVisibleItemIndex
        val offset = session.grid.firstVisibleItemScrollOffset
        val top = cover(book).fetchSemanticsNode().boundsInRoot.top
        val frameTimes = java.util.concurrent.ConcurrentLinkedQueue<Long>()
        compose.runOnUiThread {
            val choreographer = android.view.Choreographer.getInstance()
            val callback = object : android.view.Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) { frameTimes.add(frameTimeNanos); choreographer.postFrameCallback(this) }
            }
            measuredFrames = callback; choreographer.postFrameCallback(callback)
        }
        val sample = InstrumentationRegistry.getArguments().getString("sampleRateTap") == "true"
        if (sample) android.os.Debug.startMethodTracingSampling(File(app.getExternalFilesDir(null), "rate-tap-sample.trace").absolutePath, 8 * 1024 * 1024, 1000)
        val tapStartNs = System.nanoTime()
        var firstLikedNs = tapStartNs
        try {
            cover(book).performTouchInput { click() }
            compose.waitUntil(1_000) { runCatching { cover(book).assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "Finished, liked")) }.isSuccess }
            firstLikedNs = System.nanoTime()
        } finally { if (sample) android.os.Debug.stopMethodTracing() }
        val renderedMs = (firstLikedNs - tapStartNs) / 1_000_000.0
        File(app.getExternalFilesDir(null), "picker-first-render.json").writeText(org.json.JSONObject().put("sampleBooks", fixtures.size).put("tapToFirstLikedAssertionMs", renderedMs).put("includesInstrumentationSynchronization", true).toString(2))
        compose.waitUntil(10_000) { runBlocking { app.library.dao.allFeedback() }.any { it.workKey == catalogWorkKey(book) && it.verdict == "liked" } }
        compose.waitForIdle()
        val afterTop = cover(book).fetchSemanticsNode().boundsInRoot.top
        assertEquals("Rating must not move the visible cover", top, afterTop, 1f)
        assertEquals(index, session.grid.firstVisibleItemIndex)
        assertEquals(offset, session.grid.firstVisibleItemScrollOffset)
        capture("responsive-liked")
        // Four quick changes finish on liked; the latest notice means its write queue settled.
        val initialUndo = app.discovery.finishedRatings.state.value.undo?.after
        cover(book).performTouchInput { click(); click(); click(); click() }
        compose.waitUntil(10_000) {
            val latest = app.discovery.finishedRatings.state.value
            latest.undo?.after?.let { it != initialUndo } == true && latest.message == "Saved as Finished · liked" && latest.overrides.values.none { it.pending }
        }
        awaitText("Saved as Finished · liked")
        compose.waitUntil(10_000) { runBlocking { app.library.dao.allFeedback() }.any { it.workKey == catalogWorkKey(book) && it.verdict == "liked" } }
        cover(book).assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "Finished, liked"))
        compose.onNodeWithText("Undo").performClick()
        compose.waitUntil(10_000) { runBlocking { app.library.dao.allFeedback() }.none { it.workKey == catalogWorkKey(book) } }
        assertEquals(index, session.grid.firstVisibleItemIndex)
        assertEquals(offset, session.grid.firstVisibleItemScrollOffset)
        compose.onNodeWithTag("pick-books-grid").performTouchInput { swipeUp(durationMillis = 250) }
        compose.waitForIdle()
        val scrolledIndex = session.grid.firstVisibleItemIndex
        assertTrue("Populated grid must respond to a scroll gesture", scrolledIndex > index)
        measuredFrames?.let { callback -> compose.runOnUiThread { android.view.Choreographer.getInstance().removeFrameCallback(callback) } }; measuredFrames = null
        val frameGapsMs = frameTimes.toList().zipWithNext { a, b -> (b - a) / 1_000_000.0 }
        val tapFrameGapsMs = frameTimes.toList().zipWithNext().filter { (a, b) -> b >= tapStartNs && a <= firstLikedNs }.map { (a, b) -> (b - a) / 1_000_000.0 }
        File(app.getExternalFilesDir(null), "picker-responsiveness.json").writeText(org.json.JSONObject()
            .put("sampleBooks", fixtures.size).put("tapToFirstLikedAssertionMs", renderedMs)
            .put("measurement", "Wall time includes Android touch injection and Compose test synchronization; no ranking benchmark or hardware keyboard claim")
            .put("coverTopBeforePx", top).put("coverTopAfterSavePx", afterTop).put("gridIndex", index).put("gridOffsetPx", offset)
            .put("rapidTaps", 4).put("finalStoredVerdict", "liked").put("undoStoredVerdict", "cleared")
            .put("scrollGestureDurationMs", 250).put("indexAfterScrollGesture", scrolledIndex)
            .put("tapStartNanoTime", tapStartNs).put("firstLikedAssertionNanoTime", firstLikedNs).put("frameTimesNanos", org.json.JSONArray(frameTimes.toList())).put("methodSamplingEnabled", sample)
            .put("tapFrameIntervalsMs", org.json.JSONArray(tapFrameGapsMs)).put("maxTapFrameGapMs", tapFrameGapsMs.maxOrNull())
            .put("frameIntervalsMs", org.json.JSONArray(frameGapsMs)).put("frameNote", "Choreographer intervals during instrumented tap/burst/scroll flow; includes screenshot and test overhead, not production FPS").toString(2))
    }
    @Test fun freshExploreShowsCatalogPicksAndKeepsDistanceHonest() {
        app.getSharedPreferences("explore-dial", 0).edit().putString("position", "Far").commit()
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface(Modifier.fillMaxSize().safeDrawingPadding()) { Column {
            Text("Sample catalog · fresh Explore fixture", Modifier.padding(horizontal = 24.dp))
            ExploreDialScreen(app, listOf(source), emptyList(), emptyList(), emptyList(), fixtures.take(6), false, remember { ExploreDialUiState() },
                loadTopics = { BrowseTopicsBatch(emptyList(), emptyMap()) },
                loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) },
                loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) }, onRate = {}, onBrowse = {}, onOpen = {})
        } } } }
        awaitText("Catalog picks until you rate or save a few books.")
        compose.onNodeWithText("Close to home").assertIsSelected()
        compose.onNodeWithText("A step out").assertIsNotEnabled()
        compose.onNodeWithText("Far afield").assertIsNotEnabled()
        awaitText(fixtures.first().title)
        capture("explore-fresh")
    }
    @Test fun exploreEntryStableViewedPrefixLikesInterestedAndBack() {
        val feed = PickBooksFeed(PickFeedProvider { _, _, _ -> PickFeedBatch(fixtures.drop(8)) }, pageSize = 8)
        val session = PickBooksSession("Sample catalog · fixture artwork").also { it.feed = feed }
        val mode = mutableStateOf(ThemeMode.LIGHT)
        compose.setContent {
            val taste by app.discovery.feedback.collectAsState(emptyList())
            val library by app.library.books.collectAsState(emptyList())
            val scope = rememberCoroutineScope()
            AppTheme(mode.value) { Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
                Column {
                    Text("Explore · sample catalog", Modifier.padding(horizontal = 24.dp))
                    androidx.compose.runtime.CompositionLocalProvider(LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(emptyList(), emptyMap(), 0) }) {
                        DiscoverScreen(app, listOf(source), library, emptyList(), { book -> scope.launch {
                            app.library.add(Book(title = book.title, author = book.author, sourceId = book.sourceId, sourceBookId = book.id, coverUrl = book.coverUrl))
                        } }, {}, {},
                            knownCatalog = fixtures.take(8), pickerSession = session, taste = taste,
                            loadTopics = { BrowseTopicsBatch(emptyList(), emptyMap()) }, loadExploreMetadata = { fixtures.take(8) },
                            loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) },
                            loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) })
                    }
                }
            } }
        }
        awaitText("Rate books you’ve finished")
        compose.onNodeWithText("Close to home").performClick()
        awaitText(fixtures.first().title)
        capture("explore-populated")
        compose.onNodeWithText("Rate books you’ve finished").performClick()
        compose.waitUntil(10_000) { feed.state.value.books.size >= 8 }
        assertTrue(session.open)
        val first = feed.state.value.books[0]
        val second = feed.state.value.books[1]
        val prefix = feed.state.value.books.take(4).map(::catalogWorkKey)
        capture("entry-light")
        cover(first).performClick()
        compose.waitUntil(10_000) { runBlocking { app.library.dao.allFeedback() }.any { it.workKey == catalogWorkKey(first) && it.verdict == "liked" } }
        compose.waitUntil(10_000) { runBlocking { app.library.dao.allBooks() }.any { catalogWorkKey(it.discoveryBook()) == catalogWorkKey(first) && it.finished } }
        cover(first).assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "Finished, liked"))
        compose.onNodeWithText("Undo").performClick()
        compose.waitUntil(10_000) { runBlocking { app.library.dao.allBooks() }.none { catalogWorkKey(it.discoveryBook()) == catalogWorkKey(first) } }
        cover(second).performTouchInput { longClick() }
        compose.waitUntil(10_000) { runBlocking { app.library.dao.allFeedback() }.any { it.workKey == catalogWorkKey(second) && it.verdict == "disliked" } }
        compose.waitUntil(10_000) { runBlocking { app.library.dao.allBooks() }.any { catalogWorkKey(it.discoveryBook()) == catalogWorkKey(second) && it.finished } }
        assertTrue(interests.books.value.none { catalogWorkKey(it) == catalogWorkKey(second) })
        assertEquals(prefix, feed.state.value.books.take(4).map(::catalogWorkKey))
        capture("rated-disliked")
        compose.onNodeWithText("Undo").performClick()
        compose.waitUntil(10_000) { runBlocking { app.library.dao.allFeedback() }.none { it.workKey == catalogWorkKey(second) } }
        compose.onNodeWithText("Buttons").performClick()
        compose.onAllNodesWithText("Liked").onFirst().assertIsDisplayed()
        compose.onAllNodesWithText("Disliked").onFirst().assertIsDisplayed()
        compose.onNodeWithText("Gestures").performClick()
        compose.onNodeWithText(second.title).performClick()
        awaitText("By")
        compose.onNodeWithContentDescription("Mark interested").assertIsDisplayed()
        capture("preview-interested-initial")
        compose.onNodeWithContentDescription("Mark interested").performClick()
        compose.waitUntil(10_000) { interests.books.value.any { catalogWorkKey(it) == catalogWorkKey(second) } }
        assertTrue(runBlocking { app.library.dao.allFeedback() }.none { it.workKey == catalogWorkKey(second) })
        assertTrue(runBlocking { app.library.dao.allBooks() }.none { catalogWorkKey(it.discoveryBook()) == catalogWorkKey(second) })
        compose.onNodeWithContentDescription("Remove from Interested").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { interests.books.value.none { catalogWorkKey(it) == catalogWorkKey(second) } }
        compose.onNodeWithContentDescription("Mark interested").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { interests.books.value.any { catalogWorkKey(it) == catalogWorkKey(second) } }
        capture("preview-interested")
        compose.onNodeWithText("Add to library").assertIsDisplayed().performClick()
        compose.waitUntil(10_000) { runBlocking { app.library.dao.allBooks() }.any { it.sourceId == second.sourceId && it.sourceBookId == second.id && !it.finished } }
        assertTrue(runBlocking { app.library.dao.allFeedback() }.none { it.workKey == catalogWorkKey(second) })
        DesignCapture.pressBack()
        awaitText("To rate")
        compose.onNodeWithText("Interested").performClick()
        cover(second).assertExists()
        capture("interested-light")
        compose.onNodeWithContentDescription("Back to Explore").performClick()
        awaitText("Rate books you’ve finished")
        assertFalse(session.open)
        compose.onNodeWithText("Fresh start").performClick()
        awaitText("Ignoring your library and follows this session.")
        compose.onNodeWithText("Romance").performClick()
        capture("fresh-start")
    }
    @Test fun freshStartKeepsRatingsLocalRestoresNormalStateAndStartsAgain() {
        val normal = CatalogBook("pick-qa", "personal-only", "Sample personal library seed", "Personal Author")
        val session = PickBooksSession("Sample private ratings · offline catalog fixture")
        session.normalView.value = "listened"
        session.startFresh()
        val privateFeed = PickBooksFeed(PickFeedProvider { _, _, _ -> PickFeedBatch(fixtures) },
            randomStart = kotlin.random.Random(9), privateSession = true)
        session.privateFeed = privateFeed
        var shown by mutableStateOf(true)
        val originalBooks = runBlocking { app.library.dao.allBooks() }
        val originalFeedback = runBlocking { app.discovery.feedback.first() }
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            if (shown) PickBooksScreen(app, listOf(source), emptyList(), listOf(normal), emptyList(), session,
                {}, { shown = false }, loadTopics = { BrowseTopicsBatch(emptyList(), emptyMap()) },
                loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) },
                loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) })
        } } }
        awaitText("Rate books privately")
        compose.waitUntil(10_000) { privateFeed.state.value.books.isNotEmpty() }
        val first = privateFeed.state.value.books.first()
        cover(first).performClick()
        compose.runOnIdle {
            assertEquals("liked", session.privateTaste[catalogWorkKey(first)]?.verdict)
            assertEquals(originalBooks, runBlocking { app.library.dao.allBooks() })
            assertEquals(originalFeedback, runBlocking { app.discovery.feedback.first() })
            assertFalse(privateFeed.state.value.books.any { it.id == normal.id })
        }
        capture("fresh-start-private-rating")
        compose.onNodeWithText("See recommendations").performClick()
        compose.onNodeWithContentDescription("Back to rating books").performScrollTo().performClick()
        awaitText("Rate books privately")
        compose.runOnIdle { assertEquals(1, session.privateTaste.size) }
        compose.onNodeWithText("End fresh start").performClick()
        awaitText("Rate finished books")
        compose.runOnIdle {
            assertFalse(session.privateMode)
            assertTrue(session.privateTaste.isEmpty())
            assertNull(session.privateFeed)
            assertEquals("listened", session.normalView.value)
        }
        compose.onNodeWithText("Fresh start").performClick()
        awaitText("Rate books privately")
        compose.runOnIdle { assertTrue(session.privateTaste.isEmpty()); assertNotSame(privateFeed, session.privateFeed) }
        compose.onNodeWithContentDescription("Back to Explore").performClick()
        compose.runOnIdle {
            assertFalse(shown)
            assertFalse(session.privateMode)
            assertTrue(session.privateTaste.isEmpty())
            assertNull(session.privateFeed)
            assertEquals(originalBooks, runBlocking { app.library.dao.allBooks() })
            assertEquals(originalFeedback, runBlocking { app.discovery.feedback.first() })
        }
    }

}
