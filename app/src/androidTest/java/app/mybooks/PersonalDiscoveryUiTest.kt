package app.mybooks

import app.mybooks.design.DesignCapture
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.DiscoveryResult
import app.mybooks.data.Follow
import app.mybooks.data.ThemeMode
import app.mybooks.sources.AudiobookDbSource
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.CatalogSearchBatch
import app.mybooks.sources.DiscoveryTarget
import app.mybooks.sources.SourceInfo
import app.mybooks.sources.catalogWorkKey
import app.mybooks.sources.matchesDiscoveryTarget
import app.mybooks.ui.AppTheme
import app.mybooks.ui.DiscoveryHome
import app.mybooks.ui.DiscoveryHomeState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Personal discovery UI with injected catalog results, so no network is used for For you / Following.
 *
 * `app.discovery` persists hide/like choices in the installed package's own database, so these tests only run in a
 * QA application whose id ends in `.discoveryqa` or is `app.mybooks.redesignqa` and remove just the feedback they created. They never seed books.
 * Run only against a disposable emulator or that QA package, never the real `app.mybooks`.
 */
@RunWith(AndroidJUnit4::class)
class PersonalDiscoveryUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val sources = listOf(SourceInfo("audible", "Audible", "", true))
    private val loads: MutableList<DiscoveryTarget> = Collections.synchronizedList(mutableListOf())
    private lateinit var feedbackBefore: Set<String>
    private val touched = mutableListOf<CatalogBook>()

    @Before fun requireQaPackageAndRecordFeedback() {
        val pkg = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        assumeTrue("Needs a QA package id ending in .discoveryqa or app.mybooks.redesignqa (found $pkg); refusing to touch real feedback.", (pkg.endsWith(".discoveryqa") || pkg in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa")))
        feedbackBefore = runBlocking { app.discovery.feedback.first() }.map { catalogWorkKey(it.book) }.toSet()
    }

    @After fun removeOnlyFeedbackCreatedByThisTest() {
        if (!::feedbackBefore.isInitialized) return
        runBlocking {
            touched.distinctBy(::catalogWorkKey).filter { catalogWorkKey(it) !in feedbackBefore }.forEach { app.discovery.rate(it, null) }
        }
    }

    // ---- fixtures ---------------------------------------------------------------------------

    private fun cat(id: String, title: String, author: String, series: String? = null, release: String? = null, source: String = "librivox", description: String = "") =
        CatalogBook(source, id, title, author, description = description, series = series, releaseDate = release)

    private fun local(id: String, title: String, author: String, series: String? = null, finished: Boolean = false, owned: Boolean = true, lastPlayed: Long = 1) =
        Book(id = id, title = title, author = author, series = series, finished = finished, lastPlayedAt = lastPlayed,
            tracks = if (owned) listOf(AudioTrack("file:///$id.m4b", "$id.m4b", 60_000)) else emptyList())

    private fun fakeLoad(vararg catalog: CatalogBook): suspend (DiscoveryTarget, Boolean, (DiscoveryResult) -> Unit) -> DiscoveryResult = { target, _, _ ->
        loads += target
        DiscoveryResult(catalog.filter { target.kind != "topic" && matchesDiscoveryTarget(it, target) }, checkedAt = 1_700_000_000_000)
    }

    private fun show(
        saved: List<Book> = emptyList(), follows: List<Follow> = emptyList(), theme: ThemeMode = ThemeMode.LIGHT,
        loadCached: suspend (List<DiscoveryTarget>) -> Map<String, DiscoveryResult> = { emptyMap() },
        mounted: () -> Boolean = { true },
        load: suspend (DiscoveryTarget, Boolean, (DiscoveryResult) -> Unit) -> DiscoveryResult,
    ) {
        compose.setContent {
            AppTheme(theme) {
                androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.background) {
                // Held above the conditional mount, like App.kt holds it above bottom navigation.
                val retained = remember { DiscoveryHomeState() }
                if (mounted()) DiscoveryHome(app, sources, saved, follows, onSave = {}, onFollow = {}, onFollowSeries = {}, onUnfollow = {}, onDownload = {},
                    onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {}, retainedState = retained, loadCached = loadCached, load = load,
                    loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) })
                }
            }
        }
    }

    // Network gate: while `blocking`, every load parks on `gate` and cannot finish until the test releases it.
    private val gate = CompletableDeferred<Unit>()
    private val blocking = AtomicBoolean(false)
    private val finishedLoads = AtomicInteger(0)

    @After fun releaseNetworkGate() { gate.complete(Unit) }

    private fun gatedLoad(catalog: () -> List<CatalogBook>): suspend (DiscoveryTarget, Boolean, (DiscoveryResult) -> Unit) -> DiscoveryResult = { target, _, _ ->
        loads += target
        if (blocking.get()) gate.await()
        val result = DiscoveryResult(catalog().filter { target.kind != "topic" && matchesDiscoveryTarget(it, target) }, checkedAt = 1_700_000_000_000)
        finishedLoads.incrementAndGet()
        result
    }

    private fun upcomingAudio(id: String, title: String, author: String) =
        cat(id, title, author, release = java.time.LocalDate.now().plusDays(30).toString(), source = "audible")

    private fun scroller() = compose.onNode(hasScrollToNodeAction())

    /** Lazy rows are not composed until reached, so wait by scrolling to them. */
    private fun reveal(text: String): SemanticsNodeInteraction {
        compose.waitUntil(15_000) { runCatching { scroller().performScrollToNode(hasText(text)) }.isSuccess }
        return compose.onNodeWithText(text)
    }

    /** Tops compare only within one scroll position, so scroll to the first row and read all rows from that same layout. */
    private fun assertOrdered(vararg texts: String) {
        reveal(texts.first())
        val tops = texts.map { text ->
            compose.onAllNodesWithText(text).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top
                ?: throw AssertionError("'$text' is not composed together with '${texts.first()}'; use a taller device or fewer fixtures")
        }
        assertEquals("Unexpected order of ${texts.toList()}: $tops", tops.sorted(), tops)
        assertEquals("Rows must not share a position: $tops", tops.size, tops.distinct().size)
    }
    private fun untilGone(text: String) = compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }
    private fun feedbackNow() = runBlocking { app.discovery.feedback.first() }

    // Library shared by the series scenarios: Saga #1 finished, #3 owned, #2 missing (and older than both).
    private val ann = "Ann Writer"
    private val sagaSaved get() = listOf(
        local("s1", "QA Saga One", ann, "QA Saga #1", finished = true, lastPlayed = 30),
        local("s3", "QA Saga Three", ann, "QA Saga #3", lastPlayed = 20),
    )
    private val sagaCatalog get() = arrayOf(
        cat("c1", "QA Saga One", ann, "QA Saga #1", "2005-01-01"),
        cat("c2", "QA Saga Two", ann, "QA Saga #2", "1999-05-05"),
        cat("c3", "QA Saga Three", ann, "QA Saga #3", "2010-01-01"),
    )

    // ---- scenarios --------------------------------------------------------------------------

    @Test fun freshInstallWithNoLibraryOrFollowsExplainsHowToStartAndOffersExplore() {
        assumeTrue("Needs an empty feedback table in the QA package", feedbackBefore.isEmpty())
        show(load = fakeLoad(*sagaCatalog))
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Make this shelf yours").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Follow an author or series, save books, or mark a book as liked.").assertExists()
        assertTrue("No library, follows or taste means nothing to look up", loads.isEmpty())
        // All three views are reachable.
        listOf("For you", "Following", "Explore").forEach { compose.onNodeWithText(it).assertExists() }
        compose.onNodeWithText("Explore books").assertHasClickAction().performClick()
        // Explore replaces the empty state (note: DiscoverScreen uses the app's own catalog loader).
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Rate books you’ve finished").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodesWithText("Make this shelf yours").fetchSemanticsNodes().isEmpty())
    }

    @Test fun followingTabWithoutFollowsShowsEmptyStateWithExploreAction() {
        show(load = fakeLoad(*sagaCatalog))
        compose.onNodeWithText("Following").performClick()
        reveal("Start with an author you enjoy")
        compose.onNodeWithText("Follow authors, narrators or series from book details.").assertExists()
        reveal("Explore books").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Rate books you’ve finished").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun finishedFirstBookAndOwnedThirdSuggestMissingSecondEvenWhenOlder() {
        show(saved = sagaSaved, load = fakeLoad(*sagaCatalog))
        reveal("Next in your series").assertExists()
        reveal("QA Saga Two").assertIsDisplayed()
        // Its reason is the reading-order one, and it is not presented as a book the listener already owns.
        compose.onNodeWithText("Next unread", substring = true).assertExists()
        compose.onNodeWithText("New to your library", substring = true).assertExists()
        // The finished first book and owned third book are not suggested as the next listen.
        assertTrue(compose.onAllNodesWithText("QA Saga One").fetchSemanticsNodes().isEmpty())
        assertTrue("A series target was requested", loads.any { it.kind == "series" && it.name == "QA Saga" })
        // Owned book stays under its own shelf.
        reveal("Already on your shelf").assertExists()
        reveal("QA Saga Three").assertExists()
        assertOrdered("Next in your series", "QA Saga Two", "Already on your shelf", "QA Saga Three")
    }

    @Test fun followingOpensSeriesInReadingOrderAndKeepsExtrasSeparate() {
        val extras = arrayOf(
            cat("e1", "QA Saga: Collected Stories", ann, "QA Saga #4"),
            cat("e2", "QA Saga Prequel Novella", ann, "QA Saga"),
        )
        show(follows = listOf(Follow("series", "QA Saga")), load = fakeLoad(cat("c3", "QA Saga Three", ann, "QA Saga #3"),
            cat("c1", "QA Saga One", ann, "QA Saga #1"), *extras, cat("c2", "QA Saga Two", ann, "QA Saga #2")))
        compose.onNodeWithText("Following").performClick()
        reveal("QA Saga").performClick()

        reveal("Known series order").assertExists()
        reveal("Catalogs may be incomplete. Extras and unknown positions are kept separate.").assertExists()
        reveal("Numbered books").assertExists()
        reveal("QA Saga One")
        // Only the first unread numbered book is the next one.
        compose.onAllNodesWithText("Next unread", substring = true).assertCountEquals(1)
        assertTrue("series was fetched for the opened target", loads.any { it.kind == "series" && it.name == "QA Saga" })
        // Fixtures were supplied out of order; the screen must show 1, 2, 3 and then keep extras apart.
        assertOrdered("QA Saga One", "QA Saga Two", "QA Saga Three")
        reveal("Extras and other positions")
        reveal("QA Saga: Collected Stories").assertExists()
        reveal("QA Saga Prequel Novella").assertExists()
        compose.onAllNodesWithText("Check reading order before starting").assertCountEquals(2)
        compose.onNodeWithText("Follow series").assertDoesNotExist()
        reveal("Unfollow series").assertExists()
        // Back returns to the Following list.
        compose.onNodeWithContentDescription("Back to discovery").performClick()
        reveal("Authors you follow")
    }

    @Test fun hidingASuggestionPersistsAndUndoRestoresIt() {
        val reader = "Cy Reader"
        show(saved = listOf(local("l1", "QA Shelf Book", reader)),
            load = fakeLoad(cat("p1", "QA Standalone", reader, description = "A quiet standalone."), cat("p2", "QA Second Pick", reader)))
        reveal("Discover your next listen")
        reveal("QA Standalone").assertExists()
        touched += cat("p1", "QA Standalone", reader)

        compose.onNodeWithContentDescription("Options for QA Standalone").performScrollTo().performClick()
        compose.onNodeWithText("Not interested").performClick()
        untilGone("QA Standalone")
        reveal("Hidden: QA Standalone")
        reveal("Reset hidden and disliked books").assertExists()
        compose.waitUntil(15_000) { feedbackNow().any { it.book.title == "QA Standalone" && it.verdict == "hidden" } }
        // The other suggestion is unaffected.
        reveal("QA Second Pick").assertExists()

        compose.onNodeWithText("Undo").performScrollTo().performClick()
        reveal("QA Standalone").assertExists()
        untilGone("Hidden: QA Standalone")
        compose.waitUntil(15_000) { feedbackNow().none { it.book.title == "QA Standalone" } }
        compose.onNodeWithText("Reset hidden and disliked books").assertDoesNotExist()
        assertEquals("Only this test's feedback was touched and removed", feedbackBefore, feedbackNow().map { catalogWorkKey(it.book) }.toSet())
    }

    @Test fun metadataOnlyBookOpensDetailWithoutAudioSourcesOrInventedFacts() {
        val previousSources = app.sources.discoverySelection.value
        app.sources.selectDiscoverySources(emptySet())
        try {
        val reader = "Cy Reader"
        val meta = cat("abcdefghijkl", "QA Metadata Only", reader, source = AudiobookDbSource.ID, description = "Metadata description from a catalog.")
        show(saved = listOf(local("l1", "QA Shelf Book", reader)), theme = ThemeMode.DARK, load = fakeLoad(meta))
        reveal("QA Metadata Only").performClick()

        // The sheet is a separate window; wait for its observable content.
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Sources").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("No matching audio source found yet.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Find audio sources").assertDoesNotExist()
        compose.onNodeWithText("Metadata description from a catalog.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Add to library").assertIsDisplayed().assertIsEnabled()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Searching other sources…").fetchSemanticsNodes().isEmpty() }
        DesignCapture.capture(compose, "library-actions-discovery-detail-add", hasText("Add to library"),
            "DiscoveryHome browse to metadata-only native detail sheet; injected offline catalog result; no parent App navigation",
            ThemeMode.DARK, "discovery-detail-navigation")
        // A metadata catalog is not a place to download from and supplies no recording facts.
        compose.onAllNodesWithText("AudiobookDB").assertCountEquals(0)
        compose.onAllNodesWithText("Length").assertCountEquals(0)
        compose.onAllNodesWithText("Price not listed").assertCountEquals(0)
        compose.onAllNodesWithText("Download", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("Sign in to download").assertCountEquals(0)
        DesignCapture.pressBack()
        compose.onNodeWithText("Sources").assertDoesNotExist()
        } finally {
            app.sources.selectDiscoverySources(previousSources ?: app.sources.sources.value.map { it.id }.toSet())
            if (previousSources == null) app.getSharedPreferences("discovery-sources", 0).edit().remove("enabled").commit()
        }
    }

    @Test fun lightThemeScreenshot() = captureTheme(ThemeMode.LIGHT, "personal-discovery-light.png")
    @Test fun darkThemeScreenshot() = captureTheme(ThemeMode.DARK, "personal-discovery-dark.png")

    private fun captureTheme(theme: ThemeMode, file: String) {
        val upcoming = cat("upcoming", "QA Upcoming Audio", ann, release = java.time.LocalDate.now().plusDays(30).toString(), source = "audible")
        show(saved = sagaSaved, theme = theme, load = fakeLoad(*sagaCatalog, upcoming))
        reveal("QA Saga Two").assertIsDisplayed()
        assertOrdered("Upcoming and new audio", "QA Upcoming Audio", "Next in your series", "QA Saga Two")
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Finding books…").fetchSemanticsNodes().isEmpty() }
        File(app.cacheDir, file).outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        assertTrue(File(app.cacheDir, file).length() > 0)
    }

    // ---- cache retention --------------------------------------------------------------------

    @Test fun loadedUpcomingAudioSurvivesTabSwitchAndLeavingCompositionWhileRefreshIsPending() {
        val author = "Ann Writer"
        val upcoming = upcomingAudio("up1", "QA Retained Upcoming", author)
        var mounted by mutableStateOf(true)
        show(follows = listOf(Follow("author", author)), loadCached = { emptyMap() }, mounted = { mounted }, load = gatedLoad { listOf(upcoming) })
        reveal("QA Retained Upcoming").assertIsDisplayed()
        compose.waitUntil(15_000) { finishedLoads.get() >= 1 }
        blocking.set(true)

        // Following -> For you restarts the refresh, which now parks on the gate.
        val before = loads.size
        compose.onNodeWithText("Following").performClick()
        compose.onNodeWithText("For you").performClick()
        compose.waitUntil(15_000) { loads.size > before }
        assertFalse("Refresh must still be pending", gate.isCompleted)
        reveal("QA Retained Upcoming").assertIsDisplayed()

        // Simulate switching bottom tabs: Home leaves composition, then returns with the same holder.
        val beforeRemount = loads.size
        compose.runOnIdle { mounted = false }
        compose.waitUntil(15_000) { compose.onAllNodesWithText("For you").fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { mounted = true }
        compose.waitUntil(15_000) { loads.size > beforeRemount }
        assertFalse("Refresh must still be pending", gate.isCompleted)
        reveal("QA Retained Upcoming").assertIsDisplayed()
    }

    @Test fun refreshKeepsOldUpcomingVisibleUntilNewResultArrives() {
        val author = "Ann Writer"
        val current = java.util.concurrent.atomic.AtomicReference(upcomingAudio("old", "QA Old Upcoming", author))
        show(follows = listOf(Follow("author", author)), loadCached = { emptyMap() }, load = gatedLoad { listOf(current.get()) })
        reveal("QA Old Upcoming").assertIsDisplayed()
        compose.waitUntil(15_000) { finishedLoads.get() >= 1 }
        blocking.set(true)

        // The button is disabled while loading, so wait for the first load to settle.
        val before = loads.size
        compose.waitUntil(15_000) {
            scroller().performScrollToIndex(0)
            compose.onAllNodes(hasContentDescription("Refresh discovery") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Refresh discovery").performClick()
        compose.waitUntil(15_000) { loads.size > before }
        assertFalse("Refresh must still be pending", gate.isCompleted)
        compose.onNodeWithText("Refreshing suggestions…").assertExists()
        reveal("QA Old Upcoming").assertIsDisplayed()
        compose.onAllNodesWithText("QA New Upcoming").assertCountEquals(0)

        current.set(upcomingAudio("new", "QA New Upcoming", author))
        gate.complete(Unit)
        reveal("QA New Upcoming").assertIsDisplayed()
        untilGone("QA Old Upcoming")
    }

    @Test fun cachedUpcomingForLaterTargetAppearsWhileNetworkSlotsAreBusy() {
        val authors = (1..15).map { "Writer $it" }
        blocking.set(true)
        val cachedFor = Collections.synchronizedList(mutableListOf<DiscoveryTarget>())
        show(follows = authors.map { Follow("author", it) }, load = gatedLoad { emptyList() }, loadCached = { targets ->
            // Restore a cached target beyond the initial 12 network checks.
            val third = targets.getOrNull(14)
            if (third == null) emptyMap() else {
                cachedFor += third
                mapOf(third.key to DiscoveryResult(listOf(upcomingAudio("cached", "QA Cached Upcoming", third.name)), checkedAt = 1_700_000_000_000))
            }
        })
        reveal("QA Cached Upcoming").assertIsDisplayed()
        // Both network slots are parked on the gate, so the row can only have come from the cache read.
        compose.waitUntil(15_000) { loads.size >= 2 }
        assertTrue("Needs at least two started network loads, saw ${loads.size}", loads.size >= 2)
        assertFalse("Network gate must still be closed", gate.isCompleted)
        assertEquals(0, finishedLoads.get())
        assertEquals("releases", cachedFor.first().kind)
    }
}
