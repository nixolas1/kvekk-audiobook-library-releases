package app.mybooks

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.*
import app.mybooks.design.*
import app.mybooks.sources.*
import app.mybooks.ui.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

/** Offline native discovery destination with explicitly synthetic sample catalog. */
class DiscoveryRecommendationsJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private var books = (1..24).map { CatalogBook("journey-qa", "$it", "Sample · Harbour of Stars $it", "Sample Author $it", tags = listOf("Science fiction")) }
    private val sources = listOf(SourceInfo("journey-qa", "Sample catalog", "", false))
    @Before fun setup() {
        check(app.packageName == "app.mybooks.dialqa")
        cleanup()
        val covers = listOf("wave.jpg", "almond.jpg").map { name ->
            val file = java.io.File(app.cacheDir, "discovery-journey-$name")
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets.open("release-fixtures/$name").use { input -> file.outputStream().use(input::copyTo) }
            file.toURI().toString()
        }
        books = books.mapIndexed { index, book -> book.copy(coverUrl = covers[index % covers.size]) }
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
    }
    @After fun cleanup() {
        if (app.packageName != "app.mybooks.dialqa") return
        runBlocking {
            app.library.dao.allBooks().filter { it.sourceId == "journey-qa" }.forEach { app.library.dao.removeBook(it) }
            books.forEach { app.library.dao.clearFeedback(catalogWorkKey(it)) }
        }
        app.getSharedPreferences("recommendation-archive", 0).edit().clear().commit()
    }
    private fun capture(name: String, ready: SemanticsMatcher, state: String) = DesignCapture.capture(compose, name, ready,
        "Offline sample catalog; " + state, ThemeMode.DARK, "discovery-journey", captureScope = "full-screen")
    @Test fun freshStartRatingsStayPrivateAndRecommendationsHaveNoReadAction() {
        val beforeBooks = runBlocking { app.library.dao.allBooks() }
        val beforeFeedback = runBlocking { app.library.dao.allFeedback() }
        val session = PickBooksSession("Sample catalog · offline fixture").also {
            it.privateMode = true
            it.privateFeed = PickBooksFeed(PickFeedProvider { _, _, _ -> PickFeedBatch(books) }, pageSize = 24)
        }
        compose.setContent { DesignComponent(ThemeMode.DARK) {
            PickBooksScreen(app, sources, emptyList(), books, emptyList(), session, {}, {},
                onSave = { candidate -> runBlocking { app.library.add(Book(title = candidate.title, author = candidate.author, sourceId = candidate.sourceId, sourceBookId = candidate.id)) } },
                loadTopics = { BrowseTopicsBatch(emptyList(), emptyMap()) },
                loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) },
                loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) })
        } }
        DesignCapture.awaitDisplayed(compose, hasTestTag(pickCoverTag(books.first())))
        capture("fresh-start-rating-context-dark", hasText("End fresh start"), "private rating stage, no persistent ratings")
        compose.onNodeWithTag(pickCoverTag(books.first())).performClick()
        compose.waitUntil(5_000) { session.privateTaste.isNotEmpty() }
        assertEquals(beforeBooks, runBlocking { app.library.dao.allBooks() })
        assertEquals(beforeFeedback, runBlocking { app.library.dao.allFeedback() })
        compose.onNodeWithText("See recommendations").performClick()
        DesignCapture.awaitDisplayed(compose, hasText("Your recommendations"))
        compose.onNodeWithText("A step out").performClick()
        val more = hasContentDescription("More actions for", substring = true)
        DesignCapture.awaitDisplayed(compose, more)
        capture("private-recommendations-context-dark", more, "private recommendations with supported picks after one temporary like")
        compose.onAllNodesWithText("Mark as read").assertCountEquals(0)
        compose.onAllNodes(more).onFirst().performScrollTo().performClick()
        compose.onNodeWithText("Mark series as read…").assertDoesNotExist()
        DesignCapture.pressBack()
        val firstTitle = compose.onAllNodes(more).onFirst().fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription].first().removePrefix("More actions for ")
        compose.onAllNodesWithText("Add to library").onFirst().performScrollTo().performClick()
        compose.waitUntil(5_000) { runBlocking { app.library.dao.allBooks() }.any { it.title == firstTitle } }
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("More actions for $firstTitle").fetchSemanticsNodes().isEmpty() }
        assertEquals(beforeFeedback, runBlocking { app.library.dao.allFeedback() })
    }
    @Test fun discoveryCoverLongPressOpensIndependentActions() {
        val ui = ExploreDialUiState()
        compose.setContent { DesignComponent(ThemeMode.DARK) {
            ExploreDialScreen(app, sources, emptyList(), emptyList(), emptyList(), books, false, ui,
                loadTopics = { BrowseTopicsBatch(emptyList(), emptyMap()) },
                loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) },
                loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) },
                onRate = {}, onBrowse = {}, onOpen = {}, privateMode = true)
        } }
        val action = SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
        DesignCapture.awaitDisplayed(compose, action)
        compose.onAllNodes(action).onFirst().performTouchInput { longClick() }
        capture("discovery-long-press-actions-dark", hasText("Archive recommendation"), "native cover long press, separate archive and thumbs-down actions")
        compose.onNodeWithText("Archive recommendation").assertIsDisplayed()
        compose.onNodeWithText("Thumbs down · recommend less").assertIsDisplayed()
    }
    @Test fun readConfirmationDismissesAfterThreeSeconds() {
        val ui = ExploreDialUiState()
        compose.setContent { DesignComponent(ThemeMode.DARK) {
            ExploreDialScreen(app, sources, emptyList(), emptyList(), emptyList(), books, false, ui,
                loadTopics = { BrowseTopicsBatch(emptyList(), emptyMap()) },
                loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) },
                loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) },
                onRate = {}, onBrowse = {}, onOpen = {}, detailed = true)
        } }
        DesignCapture.awaitDisplayed(compose, hasText("Mark as read"))
        compose.mainClock.autoAdvance = false
        compose.onAllNodesWithText("Mark as read").onFirst().performScrollTo().performClick()
        compose.mainClock.advanceTimeBy(300)
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Marked read").fetchSemanticsNodes().isNotEmpty() }
        compose.mainClock.advanceTimeBy(2_500)
        compose.onNodeWithText("Marked read").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("Marked read").assertDoesNotExist()
        compose.mainClock.autoAdvance = true
    }
    @Test fun archiveAndThumbsDownRemainSeparateFromFinishedState() {
        val ui = ExploreDialUiState()
        compose.setContent { DesignComponent(ThemeMode.DARK) {
            ExploreDialScreen(app, sources, emptyList(), emptyList(), emptyList(), books, false, ui,
                loadTopics = { BrowseTopicsBatch(emptyList(), emptyMap()) },
                loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) },
                loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) },
                onRate = {}, onBrowse = {}, onOpen = {}, detailed = true)
        } }
        val more = hasContentDescription("More actions for", substring = true)
        DesignCapture.awaitDisplayed(compose, more)
        capture("recommendations-actions-context-dark", more, "detailed recommendations before dismissing a sample book")
        val before = runBlocking { app.library.dao.allFeedback() }
        compose.onAllNodes(more).onFirst().performScrollTo().performClick()
        capture("recommendations-action-menu-dark", hasText("Archive recommendation"), "separate archive and thumbs down menu")
        compose.onNodeWithText("Archive recommendation").performClick()
        compose.waitForIdle()
        assertEquals(before, runBlocking { app.library.dao.allFeedback() })
        compose.onAllNodes(more).onFirst().performScrollTo().performClick()
        compose.onNodeWithText("Thumbs down · recommend less").performClick()
        compose.waitUntil(5_000) { runBlocking { app.library.dao.allFeedback() }.any { it.verdict == "not-for-me" } }
        assertTrue(runBlocking { app.library.dao.allBooks() }.none { it.sourceId == "journey-qa" && it.finished })
    }
}
