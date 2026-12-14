package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.SourceOrderPreferences
import app.mybooks.data.ThemeMode
import app.mybooks.data.orderSources
import app.mybooks.design.DesignCapture
import app.mybooks.playback.PlaybackConnection
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.CatalogGroup
import app.mybooks.sources.catalogWorkKey
import app.mybooks.sources.libro.*
import app.mybooks.ui.sources.NativeSourceUi
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Actual listener navigation in a dedicated QA package; never clears the existing library. */
class LibroSourceOrderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private lateinit var playback: PlaybackConnection
    private lateinit var booksBefore: List<Book>
    private lateinit var initialOrder: List<String>
    private var sentinel: Book? = null

    @Before fun setup() {
        check(app.packageName == "app.mybooks.redesignqa")
        check(compose.activity.resources.configuration.fontScale == 1f)
        runBlocking {
            app.library.dao.book("libro-context-sample")?.let { stale ->
                check(stale.title in setOf("Sample · The Lantern Keeper", "Sample · Foreign ISBN recording"))
                app.library.dao.removeBook(stale)
            }
            if (app.library.dao.book("libro-preservation-sample") == null) {
                sentinel = Book(id = "libro-preservation-sample", title = "Sample · Existing library record", author = "Sample Author",
                    finished = true, positionMs = 12_500, durationMs = 60_000, sourceId = "fixture",
                    tracks = listOf(AudioTrack("file:///synthetic-existing-audio.m4b", "Synthetic existing audio.m4b", 60_000, sizeBytes = 1000)))
                app.library.dao.save(requireNotNull(sentinel))
            }
        }
        booksBefore = runBlocking { app.library.dao.allBooks() }
        initialOrder = app.sourceOrder.state.value
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.LIGHT))
        compose.runOnUiThread { compose.activity.enableEdgeToEdge(); playback = PlaybackConnection(app) }
    }
    @After fun cleanup() {
        if (!::playback.isInitialized) return
        compose.runOnUiThread { playback.release() }
        app.sourceOrder.update(initialOrder)
        assertEquals("Source controls preserve every saved library record", booksBefore, runBlocking { app.library.dao.allBooks() })
        sentinel?.let { runBlocking { app.library.dao.removeBook(it) } }
    }
    private fun launch(sample: Boolean = false) {
        if (!sample) DesignCapture.launchListener(compose, app, playback)
        else {
            app.welcome.finish(skipped = true)
            compose.setContent { AppTheme(ThemeMode.LIGHT) { Column(Modifier.fillMaxSize()) {
                Text("Sample data · no live account or download", Modifier.padding(horizontal = 24.dp).statusBarsPadding())
                Box(Modifier.weight(1f)) { MyAudiobooks(app, playback) }
            } } }
        }
    }
    private fun capture(name: String, ready: SemanticsMatcher, state: String) = DesignCapture.capture(
        compose, name, ready, state, ThemeMode.LIGHT, "libro-source-order-context", "full-screen")

    @Test fun reorderResetPersistsWithoutChangingLibraryOrDiscovery() {
        app.sourceOrder.reset()
        val discovery = app.sources.sources.value.associate { it.id to app.sources.discoveryEnabled(it.id) }
        launch()
        val profile = hasText("Profile") and hasClickAction()
        DesignCapture.awaitDisplayed(compose, profile)
        compose.onNode(profile).performClick()
        compose.onNode(hasText("Source order") and hasClickAction()).performScrollTo().performClick()
        val ordered = orderSources(app.sources.sources.value, emptyList()) { it.id }
        val second = ordered[1]
        val down = hasContentDescription("Move Audible down")
        DesignCapture.awaitDisplayed(compose, down)
        capture("source-order-before-light", down, "Actual Profile Source order; default provider order; isolated QA installation")
        compose.onNode(down).performClick()
        compose.runOnIdle {
            assertTrue(app.sourceOrder.state.value.indexOf(second.id) < app.sourceOrder.state.value.indexOf("audible"))
            assertEquals(app.sourceOrder.state.value, SourceOrderPreferences(app).state.value)
        }
        val secondBounds = compose.onNodeWithText(second.name).fetchSemanticsNode().boundsInRoot
        val audible = compose.onNodeWithText("Audible").fetchSemanticsNode().boundsInRoot
        assertTrue("Moving Audible down changes visible row order", secondBounds.top < audible.top)
        capture("source-order-after-light", down, "Actual Source order after one down action; ${second.name} precedes Audible; persisted preference reloaded")
        compose.onNodeWithText("Reset to default").performClick()
        compose.runOnIdle { assertTrue(app.sourceOrder.state.value.isEmpty()); assertTrue(SourceOrderPreferences(app).state.value.isEmpty()) }
        assertTrue(compose.onNodeWithText("Audible").fetchSemanticsNode().boundsInRoot.top < compose.onNodeWithText(second.name).fetchSemanticsNode().boundsInRoot.top)
        assertEquals(discovery, app.sources.sources.value.associate { it.id to app.sources.discoveryEnabled(it.id) })
        capture("source-order-reset-light", down, "Actual Source order reset restores default; discovery switches and existing library unchanged")
    }

    private fun fixtureAccount(owned: Boolean, fail: Boolean = false) = object : LibroAccountUi {
        override fun isSignedIn() = owned || fail
        override suspend fun signIn(email: String, password: String) = Unit
        override suspend fun library(): List<CatalogBook> {
            if (fail) error("Constructed account failure")
            return if (owned) listOf(CatalogBook("librofm", "9781501977824", "Sample · The Lantern Keeper", "Sample Author")) else emptyList()
        }
        override fun disconnect() = Unit
        override suspend fun supportsDownload(isbn: String) = owned
    }

    private fun replaceUi(provider: NativeSourceUi): NativeSourceUi {
        @Suppress("UNCHECKED_CAST") val bindings = app.nativeSourceUi as MutableMap<String, NativeSourceUi>
        return requireNotNull(bindings.put("librofm", provider))
    }
    private fun restoreUi(provider: NativeSourceUi) {
        @Suppress("UNCHECKED_CAST") val bindings = app.nativeSourceUi as MutableMap<String, NativeSourceUi>
        bindings["librofm"] = provider
    }

    @Test fun libroOwnedAndPurchaseActionsInActualSavedDetails() = details(true)
    @Test fun libroUnownedPurchaseInActualCatalogDetails() {
        val offer = CatalogBook("librofm", "9781501977824", "Sample · The Lantern Keeper", "Sample Author",
            description = "Synthetic catalog fixture. No live account or purchase.", narrator = "Sample Narrator", durationMs = 43_200_000,
            releaseDate = "2026-09-15", sourceUrl = "https://libro.fm/audiobooks/9781501977824")
        val discovery = app.sources.sources.value.filter { app.sources.discoveryEnabled(it.id) }.map { it.id }.toSet()
        val previous = replaceUi(LibroNativeUi(app, app.libroLibrary, fixtureAccount(false)))
        try {
            app.sources.selectDiscoverySources(setOf(LibroSource.ID))
            app.welcome.finish(skipped = true)
            val sources = app.sources.sources.value
            compose.setContent { AppTheme(ThemeMode.LIGHT) {
                MyAudiobooks(app, playback)
                DiscoverDetail(app, CatalogGroup(catalogWorkKey(offer), offer, listOf(offer)), sources,
                    booksBefore, emptyList(), {}, {}, {}, {}, {}, {}, {})
            } }
            val inCard = hasAnyAncestor(hasTestTag("detail-source-card-librofm"))
            compose.onNodeWithTag("detail-source-card-librofm").performScrollTo()
            val buy = hasText("Buy") and inCard and hasClickAction()
            DesignCapture.awaitDisplayed(compose, buy)
            compose.onNode(hasText("Check library") and inCard).assertIsDisplayed()
            compose.onNodeWithText("Buy on Libro.fm").assertDoesNotExist()
            compose.onNodeWithText("Open on Libro.fm").assertDoesNotExist()
            compose.onNodeWithText("Connect Libro.fm in Sources to download owned audiobooks.").assertDoesNotExist()
            compose.onNodeWithText("Download M4B from Libro.fm").assertDoesNotExist()
            capture("libro-purchase-detail-context-light", buy, "Actual native catalog detail with labelled synthetic recording, signed out; official Buy action inside Libro.fm card, no top promotion")
        } finally { runCatching { DesignCapture.pressBack() }; restoreUi(previous); app.sources.selectDiscoverySources(discovery) }
    }

    @Test fun foreignIsbnSavedDetailNeverChecksLibroAccount() {
        var accountChecks = 0
        val fake = object : LibroAccountUi {
            override fun isSignedIn() = true
            override suspend fun signIn(email: String, password: String) = Unit
            override suspend fun library(): List<CatalogBook> { accountChecks++; return emptyList() }
            override fun disconnect() = Unit
        }
        val previous = replaceUi(LibroNativeUi(app, app.libroLibrary, fake))
        val fixture = Book(id = "libro-context-sample", title = "Sample · Foreign ISBN recording", sourceId = "fixture.foreign", sourceBookId = "9781501977824")
        val discovery = app.sources.sources.value.filter { app.sources.discoveryEnabled(it.id) }.map { it.id }.toSet()
        try {
            app.sources.selectDiscoverySources(emptySet())
            runBlocking { app.library.dao.save(fixture) }
            launch(sample = true)
            DesignCapture.awaitDisplayed(compose, hasText(fixture.title))
            compose.onNode(hasText(fixture.title) and hasClickAction()).performClick()
            DesignCapture.awaitDisplayed(compose, hasContentDescription("Refresh book sources"))
            compose.onNodeWithText("Download M4B from Libro.fm").assertDoesNotExist()
            compose.onNodeWithText("Check download availability").assertDoesNotExist()
            compose.onNodeWithContentDescription("More book actions").performClick()
            compose.onNodeWithText("Buy on Libro.fm").assertDoesNotExist()
            compose.onNodeWithText("Open on Libro.fm").assertDoesNotExist()
            compose.runOnIdle { assertEquals("Foreign ISBN must not query Libro account", 0, accountChecks) }
        } finally {
            runCatching { DesignCapture.pressBack(); DesignCapture.pressBack() }
            restoreUi(previous); app.sources.selectDiscoverySources(discovery)
            runBlocking { app.library.dao.removeBook(fixture) }
        }
    }

    private fun details(owned: Boolean) {
        val fixture = Book(id = "libro-context-sample", title = "Sample · The Lantern Keeper", author = "Sample Author",
            description = "Synthetic account and catalog fixture. No live account or download.", sourceId = "librofm", sourceBookId = "9781501977824",
            narrator = "Sample Narrator", durationMs = 43_200_000, releaseDate = "2026-09-15")
        val discovery = app.sources.sources.value.filter { app.sources.discoveryEnabled(it.id) }.map { it.id }.toSet()
        val previous = replaceUi(LibroNativeUi(app, app.libroLibrary, fixtureAccount(owned)))
        try {
            app.sources.selectDiscoverySources(emptySet())
            runBlocking { app.library.dao.save(fixture) }
            launch(sample = true)
            DesignCapture.awaitDisplayed(compose, hasText(fixture.title))
            compose.onNode(hasText(fixture.title) and hasClickAction()).performClick()
            val ready = if (owned) hasText("Download M4B from Libro.fm") and hasClickAction() else hasText("Buy on Libro.fm") and hasClickAction()
            DesignCapture.awaitDisplayed(compose, ready)
            capture("libro-${if (owned) "owned" else "purchase"}-detail-context-light", ready, "Actual saved-book detail with labelled synthetic account; owned=$owned; actions rendered but not invoked")
            compose.onNodeWithText("Added to library").assertExists()
            compose.onNodeWithContentDescription("More book actions").performClick()
            compose.onNodeWithText("Open on Libro.fm").assertIsDisplayed()
            DesignCapture.pressBack()
        } finally {
            runCatching { DesignCapture.pressBack(); compose.waitForIdle() }
            restoreUi(previous)
            app.sources.selectDiscoverySources(discovery)
            runBlocking { app.library.dao.removeBook(fixture) }
        }
    }

    @Test fun libroManagementFailureInActualApp() {
        val previous = replaceUi(LibroNativeUi(app, app.libroLibrary, fixtureAccount(false, true)))
        try {
            launch(sample = true)
            DesignCapture.openProfileSection(compose, "Sources")
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Libro.fm"))
            compose.onNodeWithText("Libro.fm").performClick()
            compose.onNode(hasText("Manage Libro.fm") and hasClickAction()).performScrollTo().performClick()
            val error = hasText("Could not load your Libro.fm library. Sync again or reconnect.")
            DesignCapture.awaitDisplayed(compose, error)
            capture("libro-management-error-context-light", error, "Actual account management with constructed connected-account sync failure; no live account")
        } finally { runCatching { DesignCapture.pressBack() }; restoreUi(previous) }
    }

    @Test fun libroLoggedOutManagementAndLoginInActualApp() {
        check(!app.libroLibrary.isSignedIn()) { "Requires isolated signed-out Libro.fm QA account" }
        launch()
        DesignCapture.openProfileSection(compose, "Sources")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Libro.fm"))
        compose.onNodeWithText("Libro.fm").performClick()
        capture("libro-source-context-light", hasText("Libro.fm"), "Actual Sources Libro.fm detail; no account connected")
        compose.onNode(hasText("Manage Libro.fm") and hasClickAction()).performScrollTo().performClick()
        capture("libro-management-context-light", hasText("Sign in to Libro.fm"), "Actual Libro.fm account management; signed out; no live account used")
    }
}
