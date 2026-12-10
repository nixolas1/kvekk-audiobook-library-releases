package app.mybooks

import androidx.compose.foundation.layout.fillMaxSize
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.sources.*
import app.mybooks.ui.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File

/** Isolated-package fixture; no real books, accounts or provider traffic. */
class SeriesReadJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val books = (1..3).map { n -> CatalogBook("series-qa", "series-qa-$n",
        if (n == 3) "Lantern Road 3: Beyond the Mountains and the Far Northern Sea" else "Lantern Road $n",
        "QA Author", series = "Lantern Saga #$n") }
    private val first get() = Book(id = "series-read-fixture-1", title = books[0].title, author = "QA Author", series = books[0].series,
        sourceId = "series-qa", sourceBookId = books[0].id, tracks = listOf(AudioTrack("file:///protected-fixture.m4b", "original.m4b", 90_000)),
        positionMs = 23_000, narrator = "Keep narrator", sizeBytes = 12, durationMs = 90_000)
    @Before fun setup() {
        assumeTrue(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa"))
        cleanupFixture()
        runBlocking { app.library.dao.save(first) }
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
    }
    @After fun cleanup() { if (app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa")) cleanupFixture() }
    private fun cleanupFixture() = runBlocking {
        app.library.dao.allBooks().filter { it.sourceId == "series-qa" }.forEach { app.library.dao.removeBook(it) }
    }
    private fun waitText(text: String) = compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())
    private fun option(title: String) = compose.onNodeWithContentDescription("Options for $title")
    private fun checked(n: Int) = compose.onNode(hasText(books[n - 1].title) and isToggleable())
    private fun capture(name: String) {
        compose.waitForIdle(); InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        Thread.sleep(250)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.getExternalFilesDir(null), "series-read-$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    /** Full-screen sample fixture; screenshot is series-read-series-overview-{theme}.png. */
    @Test fun sharedSeriesOverviewFixtureAndReadCancellation() {
        var played: Book? = null
        var selected: CatalogGroup? = null
        val theme = androidx.compose.runtime.mutableStateOf(ThemeMode.LIGHT)
        val reviewing = androidx.compose.runtime.mutableStateOf<CatalogBook?>(null)
        val fixtureArt = File(app.cacheDir, "series-fixture-almond.jpg")
        InstrumentationRegistry.getInstrumentation().context.assets.open("release-fixtures/almond.jpg").use { input -> fixtureArt.outputStream().use { input.copyTo(it) } }
        val illustrated = books.map { it.copy(coverUrl = fixtureArt.toURI().toString()) }
        compose.setContent {
            AppTheme(theme.value) { Surface(color = MaterialTheme.colorScheme.background) {
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.fillMaxSize()) {
                    androidx.compose.material3.Text("Sample series · QA fixture")
                    SeriesDetailScreen(DiscoveryTarget("series", "Lantern Saga", "QA Author"), illustrated,
                        listOf(first.copy(coverUrl = fixtureArt.toURI().toString())), false, false, {}, { reviewing.value = it }, { played = it }, { selected = it })
                    reviewing.value?.let { seed -> SeriesReadSelectionSheet(seed, books,
                        load = { _, _, _ -> DiscoveryResult(books) },
                        save = { candidate, checked -> app.library.markSeriesRead(candidate, checked) },
                        onDismiss = { reviewing.value = null }) }
                }
            } }
        }
        waitText("Continue listening")
        button("Resume").performClick()
        assertEquals(first.id, played?.id)
        assertNull(selected)
        for ((mode, label) in listOf(ThemeMode.LIGHT to "light", ThemeMode.DARK to "dark", ThemeMode.BLACK to "oled")) {
            compose.runOnIdle { theme.value = mode }
            capture("series-overview-$label")
        }
        compose.onNodeWithContentDescription("Series options").performClick()
        button("Mark books read…").performClick()
        waitText("Mark books read")
        button("Cancel").performClick()
        compose.waitUntil(10_000) { reviewing.value == null }
        assertFalse(runBlocking { app.library.dao.allBooks().single { it.id == first.id }.finished })
    }
    @Test fun seriesBooksPrecedeCoverageAndFollowRemainsReversible() {
        val followed = androidx.compose.runtime.mutableStateOf(false)
        // Unpositioned works exercise the uncertainty explanation without a next-book card.
        val unpositioned = books.take(2).map { it.copy(series = "Lantern Saga") }
        compose.setContent {
            AppTheme(ThemeMode.LIGHT) { Surface {
                SeriesDetailScreen(DiscoveryTarget("series", "Lantern Saga", "QA Author"),
                    unpositioned, emptyList(), false, followed.value, { followed.value = !followed.value },
                    {}, {}, {})
            } }
        }
        button("Follow series").performClick()
        button("Unfollow series").assertIsDisplayed()
        DesignCapture.capture(compose, "series-overview-followed-header-light", hasText("Unfollow series"),
            "Synthetic series overview after following; native follow icon and action visible", ThemeMode.LIGHT, "series-overview")
        button("Unfollow series").performClick()
        button("Follow series").assertIsDisplayed()
        val helper = "Choose a known book above; the next unread position is not confirmed."
        val list = compose.onNode(hasScrollToNodeAction())
        // Lazy items do not exist in the semantics tree until the list composes them.
        list.performScrollToNode(hasText("About known books"))
        button("About known books").assertIsDisplayed()
        val finalBook = compose.onNode(hasText(unpositioned.last().title) and hasClickAction())
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val explanation = compose.onNodeWithText(helper).fetchSemanticsNode().boundsInRoot
        val disclosure = button("About known books").fetchSemanticsNode().boundsInRoot
        assertTrue("Books must precede the catalog explanation", finalBook.bottom <= explanation.top)
        assertTrue("Coverage disclosure follows its explanation", explanation.bottom <= disclosure.top)
        DesignCapture.capture(compose, "series-overview-books-before-coverage-light", hasText(helper),
            "Synthetic series overview; final book precedes helper and collapsed catalog coverage", ThemeMode.LIGHT, "series-overview")
        button("About known books").performClick()
        val coverage = "Catalogs may be incomplete. Decimal, missing and conflicting positions are kept for review; they cannot confirm the next book."
        list.performScrollToNode(hasText(coverage))
        compose.onNodeWithText(coverage).assertIsDisplayed()
        button("Hide catalog coverage").performClick()
        compose.onNodeWithText("Catalogs may be incomplete. Decimal, missing and conflicting positions are kept for review; they cannot confirm the next book.")
            .assertDoesNotExist()
    }
    @Test fun coversFanOutOncePerSeriesVisit() {
        // Native title covers draw synchronously, so image decoding cannot move the sampled frames.
        val titles = listOf("The Glass Harbor", "Crown of Ash", "The Winter Gate")
        val volumes = (1..20).map { n ->
            CatalogBook("series-qa", "fan-$n", titles.getOrNull(n - 1) ?: "Lantern Chronicle $n",
                "QA Author", series = "Lantern Saga #$n")
        }
        val candidates = mutableStateOf(emptyList<CatalogBook>())
        val visiting = mutableStateOf(true)
        compose.setContent {
            AppTheme(ThemeMode.LIGHT) { Surface {
                if (visiting.value) SeriesDetailScreen(DiscoveryTarget("series", "Lantern Saga", "QA Author"),
                    candidates.value, emptyList(), false, false, {}, {}, {}, {})
            } }
        }
        val bouquet = compose.onNodeWithTag("series-cover-bouquet")
        val clock = compose.mainClock
        fun nextFrame(change: () -> Unit) {
            compose.runOnIdle(change)
            clock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        // Sample the flat cover colors so text, antialiased corners and stacked shadows do not affect the bounds.
        val coverColors = setOf(0xff8b4f2c.toInt(), 0xff6b6147.toInt(), 0xff795342.toInt(), 0xff8a692f.toInt())
        fun coverSpan(frame: String? = null): IntRange {
            val bitmap = bouquet.captureToImage().asAndroidBitmap()
            val sampleRows = (bitmap.height / 4..bitmap.height * 3 / 4 step 4)
            val columns = 0 until bitmap.width
            fun isCover(x: Int) = sampleRows.any { y -> bitmap.getPixel(x, y) in coverColors }
            val span = columns.first(::isCover)..columns.last(::isCover)
            if (frame != null) {
                val image = compose.onRoot().captureToImage().asAndroidBitmap()
                File(app.getExternalFilesDir(null), "series-fan-$frame.png").outputStream().use {
                    image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            return span
        }
        clock.autoAdvance = false
        try {
            bouquet.assertDoesNotExist()
            nextFrame { candidates.value = volumes.take(1) }
            val single = coverSpan()
            clock.advanceTimeBy(640)
            assertEquals(single, coverSpan())
            nextFrame { candidates.value = volumes }
            val stacked = coverSpan("stacked")
            assertTrue("The title covers share the upright footprint", kotlin.math.abs(single.first - stacked.first) <= 1 &&
                kotlin.math.abs(single.last - stacked.last) <= 1)
            clock.advanceTimeBy(192)
            val opening = coverSpan("opening")
            clock.advanceTimeBy(640)
            val spread = coverSpan("settled")
            assertTrue("Left edge travels outward", spread.first < opening.first && opening.first < stacked.first)
            assertTrue("Right edge travels outward", stacked.last < opening.last && opening.last < spread.last)

            nextFrame { candidates.value = emptyList() }
            nextFrame { candidates.value = volumes }
            assertEquals("Refreshing the catalog keeps the fan open", spread, coverSpan())
            val list = compose.onNode(hasScrollToNodeAction())
            list.performScrollToIndex(15)
            clock.advanceTimeByFrame()
            bouquet.assertDoesNotExist()
            list.performScrollToIndex(0)
            clock.advanceTimeByFrame()
            assertEquals("Recreating the lazy header keeps the fan open", spread, coverSpan())

            nextFrame { visiting.value = false }
            nextFrame { visiting.value = true }
            assertEquals("Opening the same series again starts a new entrance", stacked, coverSpan("reentry"))
        } finally {
            clock.autoAdvance = true
        }
    }
    @Test fun lightMenuDraftCancelSaveNextUnreadAndPersistence() = journey(ThemeMode.LIGHT, "light")
    @Test fun darkLongTitleSelection() = journey(ThemeMode.DARK, "dark")
    private fun journey(theme: ThemeMode, label: String) {
        val other = books[0].copy(id = "other-qa", title = "Unrelated work", series = "Other Saga #1")
        compose.setContent {
            val saved by app.library.books.collectAsState(emptyList())
            AppTheme(theme) { Surface(color = MaterialTheme.colorScheme.background) {
                DiscoveryHome(app, emptyList(), saved, emptyList(), onSave = {}, onFollow = {}, onFollowSeries = {}, onUnfollow = {},
                    onDownload = {}, onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {},
                    loadCached = { emptyMap() }, load = { _, _, _ -> DiscoveryResult(books + other, checkedAt = 1_700_000_000_000) },
                    loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) })
            } }
        }
        waitText("Next in your series")
        option(books[0].title).performScrollTo().performClick()
        capture("$label-menu")
        button("Mark series read…").performClick()
        waitText("Mark books read")
        for (n in 1..3) checked(n).assertIsOn()
        compose.onNode(hasText(other.title) and isToggleable()).assertDoesNotExist()
        capture("$label-all-selected")
        checked(3).performClick().assertIsOff()
        capture("$label-last-unchecked")
        val reviewPause = InstrumentationRegistry.getArguments().getString("seriesReadReviewPauseMs")?.toLongOrNull() ?: 0
        if (reviewPause > 0) Thread.sleep(reviewPause.coerceAtMost(60_000))
        button("Cancel").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Mark books read").fetchSemanticsNodes().isEmpty() }
        assertFalse(runBlocking { app.library.dao.allBooks().single { it.id == first.id }.finished })
        option(books[0].title).performScrollTo().performClick(); button("Mark series read…").performClick()
        waitText("Mark books read")
        for (n in 1..3) checked(n).assertIsOn()
        checked(3).performClick()
        button("Save").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Options for ${books[2].title}").fetchSemanticsNodes().isNotEmpty() }
        capture("$label-next-unread")
        val persisted = runBlocking { LibraryRepository(app).dao.allBooks().filter { it.sourceId == "series-qa" } }
        assertEquals(2, persisted.size)
        val retained = persisted.single { it.id == first.id }
        assertTrue(retained.finished); assertEquals(first.tracks, retained.tracks)
        assertEquals(first.positionMs, retained.positionMs); assertEquals(first.narrator, retained.narrator)
        assertTrue(persisted.single { it.sourceBookId == books[1].id }.finished)
        assertFalse(persisted.any { it.sourceBookId == books[2].id })
    }
    @Test fun verifiedAliasesKeepNamedRowsAndOriginalRecordingOffers() {
        val series = "Worth the Candle"
        val author = "Alexander Wales"
        val one = CatalogBook("audible", "named-one", "Through Adversity: A LitRPG Adventure", author, series = "$series #1", narrator = "Named reader", durationMs = 1234)
        val genre = CatalogBook("audiobookdb", "genre-one", "A LitRPG Adventure", author, series = "$series #1", narrator = "Metadata reader", durationMs = 5678)
        val abb = CatalogBook("audiobookbay", "abb-one", series, author, abbEvidence = AbbRecordingEvidence(series, author,
            listOf("WorththeCandleThroughAdversityBook1.mp3")), narrator = "ABB reader", durationMs = 9999)
        val two = CatalogBook("audible", "named-two", "Trust and Consequences: A LitRPG Adventure", author, series = "$series #2")
        val abbTwo = CatalogBook("audiobookbay", "abb-two", "$series - Trustand Consequences - Book2", author,
            abbEvidence = AbbRecordingEvidence("$series - Trustand Consequences - Book2", author,
                listOf("WorththeCandleTrustandConsequencesPart1WorththeCandleBook2.m4a")))
        val candidates = listOf(genre, abb, one, abbTwo, two)
        var selected: CatalogGroup? = null
        compose.setContent {
            AppTheme(ThemeMode.DARK) { Surface(color = MaterialTheme.colorScheme.background) {
                SeriesDetailScreen(DiscoveryTarget("series", series, author), candidates, emptyList(), false, false,
                    {}, {}, {}, { selected = it })
            } }
        }
        val list = compose.onNode(hasScrollToNodeAction())
        list.performScrollToNode(hasContentDescription("Show 3 editions"))
        val namedRow = hasText("Through Adversity") and hasClickAction()
        compose.onNode(namedRow).assertIsDisplayed().performClick()
        assertEquals("audible", selected!!.book.sourceId)
        assertEquals(setOf(one, genre, abb), selected!!.offers.toSet())
        assertEquals("Named reader", selected!!.book.narrator)
        assertEquals(1234L, selected!!.book.durationMs)
        DesignCapture.capture(compose, "series-verified-aliases-collapsed-dark", namedRow,
            "Synthetic records model verified public ABB aliases; named first row and original recording group", ThemeMode.DARK, "series-overview")
        compose.onNodeWithContentDescription("Show 3 editions").performClick()
        list.performScrollToNode(hasText(series) and hasClickAction())
        compose.onNode(hasText(series) and hasClickAction()).performClick()
        assertEquals(abb, selected!!.book)
        assertEquals(listOf(abb), selected!!.offers)
        compose.onNode(hasText(one.title) and hasClickAction()).assertExists()
        DesignCapture.capture(compose, "series-verified-aliases-recordings-dark", hasText(series) and hasClickAction(),
            "Expanded editions retain exact public listing titles and separate recording facts", ThemeMode.DARK, "series-overview")
        compose.onNodeWithContentDescription("Hide other editions").performClick()
        list.performScrollToNode(hasText("Trust and Consequences") and hasClickAction())
        compose.onNode(hasText("Trust and Consequences") and hasClickAction()).assertIsDisplayed().performClick()
        assertEquals(setOf(two, abbTwo), selected!!.offers.toSet())
    }

}
