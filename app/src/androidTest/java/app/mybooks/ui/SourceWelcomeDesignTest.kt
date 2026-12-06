package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.ThemeMode
import app.mybooks.data.Book
import app.mybooks.data.AudioTrack
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import java.io.File
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.sources.SourceInfo
import app.mybooks.sources.CatalogSource
import app.mybooks.sources.HttpFetcher
import app.mybooks.sources.FetchResult
import app.mybooks.sources.libby.LibbyCatalogSource
import app.mybooks.playback.PlaybackConnection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Offline states only. This separate package preserves the listener QA package and account data. */
class SourceWelcomeDesignTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var connection: PlaybackConnection? = null
    @After fun release() { compose.runOnUiThread { connection?.release() } }
    private fun setup() {
        assumeTrue(compose.activity.packageName == "app.mybooks.libbydesignqa")
        check(compose.activity.resources.configuration.fontScale == 1f)
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
    }

    @Test fun unconnectedLibbyOffersConnectionAndLibraryChoice() = libby(false)
    @Test fun connectedLibbyOffersManagementWithoutChangingDiscovery() = libby(true)

    private fun libby(connected: Boolean) {
        setup()
        val enabled = mutableStateOf(true)
        var manages = 0
        var libraries = 0
        compose.setContent { DesignComponent(ThemeMode.LIGHT) {
            SourcesScreen(listOf(SourceInfo("no.deichman.libby", "Libby · Fixture Library", "Borrow audiobooks from your library.", false)), emptyList(),
                enabledSources = if (enabled.value) setOf("no.deichman.libby") else emptySet(), onEnabled = { _, value -> enabled.value = value },
                nativeUi = emptyMap(), sourceKinds = emptyMap(), onManage = {}, canChooseLibbyLibrary = true,
                onChooseLibbyLibrary = { libraries++ }, onLibbyLoans = { manages++ }, libbyConnected = connected,
                onSignIn = {}, onSignOut = {}, onSyncAudible = {}, publicLibrarySources = emptySet(), onPublicLibrary = {},
                onMarketplace = {}, onInstall = {}, onRemove = {})
        } }
        compose.onNodeWithText("Libby · Fixture Library").performScrollTo().performClick()
        val label = if (connected) "Manage connection" else "Connect to listen"
        compose.onAllNodes(hasText(label) and hasClickAction()).onLast().assertIsDisplayed()
        compose.onNodeWithText("Change library").assertIsDisplayed()
        DesignCapture.capture(compose, "libby-source-${if (connected) "connected" else "unconnected"}-light", hasText(label),
            "Offline source detail; fixture library; connected=$connected", ThemeMode.LIGHT, "sources", captureScope = "component")
        compose.onAllNodesWithContentDescription("Use Libby · Fixture Library for discovery").onLast().performClick()
        compose.runOnIdle { assertEquals(false, enabled.value); assertEquals(0, manages) }
        compose.onAllNodes(hasText(label) and hasClickAction()).onLast().performClick()
        compose.runOnIdle { assertEquals(1, manages); assertEquals(0, libraries) }
    }

    @Test fun actualLibbySourceDetailsLight() = actualSource("no.deichman.libby", "Connect to listen", "libby-source-context-light")
    @Test fun audibleSourceDetailsLight() = actualSource("audible", "Sign in", "audible-source-context-light")

    @Test fun actualSourcesCardsPreviewLight() = actualSource("no.deichman.libby", "Connect to listen", "libby-source-cards-detail-light", cards = true)

    private fun actualSource(id: String, ready: String, name: String, cards: Boolean = false) {
        setup()
        val app = compose.activity.application as AudiobookApp
        check(!app.libby.connected) { "Use the fresh isolated design package" }
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.LIGHT))
        compose.runOnUiThread { connection = PlaybackConnection(app) }
        DesignCapture.launchListener(compose, app, connection!!)
        DesignCapture.openProfileSection(compose, "Sources")
        if (cards) compose.onNodeWithText("Cards").performScrollTo().performClick()
        val sourceName = app.sources.sources.value.first { it.id == id }.name
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(sourceName))
        if (id == "no.deichman.libby") DesignCapture.capture(compose, if (cards) "sources-cards-preview-light" else "sources-rounded-list-light", hasText(sourceName), "Actual rounded Sources list with Libby visible; isolated installation", ThemeMode.LIGHT, "sources", captureScope = "full-screen")
        compose.onNodeWithText(sourceName).performClick()
        compose.onAllNodes(hasText(ready) and hasClickAction()).onLast().assertIsDisplayed()
        DesignCapture.capture(compose, name, hasText(ready), "Actual Profile Sources; disconnected fixture installation", ThemeMode.LIGHT, "sources", captureScope = "full-screen")
        if (id == "no.deichman.libby") {
            compose.onAllNodes(hasText(ready) and hasClickAction()).onLast().performClick()
            DesignCapture.awaitDisplayed(compose, hasText("Generate setup code"))
            DesignCapture.capture(compose, "libby-management-context-light", hasText("Generate setup code"), "Actual dedicated Libby page; disconnected installation", ThemeMode.LIGHT, "sources", captureScope = "full-screen")
        }
    }

    @Test fun exploreExactTitleOpensMatchingLibbyPage() {
        setup()
        val app = compose.activity.application as AudiobookApp
        val store = app.sources.javaClass.getDeclaredField("store").apply { isAccessible = true }.get(app.sources)
        val field = store.javaClass.getDeclaredField("installed").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val installed = field.get(store) as MutableMap<String, CatalogSource>
        val before = installed["no.deichman.libby"]
        val enabled = app.sources.sources.value.filter { app.sources.discoveryEnabled(it.id) }.map { it.id }.toSet()
        val library = app.sources.libbyLibrary.value
        val audio = File(app.cacheDir, "libby-journey-fixture.mp3")
        val sampleId = "libby-journey-fixture"
        val source = LibbyCatalogSource(
            app.assets.open("plugins/deichman-libby.source.json").bufferedReader().use { it.readText() },
            HttpFetcher { _, _ -> FetchResult(200,
                """{"items":[{"id":"42","title":"Fixture River Journey","description":"Sample audiobook fixture with synthetic audio. Not a real library loan.","creators":[{"role":"Author","name":"Fixture Author"}],"isAvailable":true,"subjects":[]}]}""") }, { listOf(library) })
        try {
            installed["no.deichman.libby"] = source
            app.sources.selectDiscoverySources(setOf("no.deichman.libby"))
            app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.LIGHT))
            compose.runOnUiThread { connection = PlaybackConnection(app) }
            DesignCapture.launchListener(compose, app, connection!!)
            compose.onNode(hasText("Discover") and hasClickAction()).performClick()
            compose.onNodeWithText("Explore").performClick()
            compose.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("Fixture River Journey")
            compose.onAllNodes(hasSetTextAction()).onFirst().performImeAction()
            val resultRow = hasText("Fixture River Journey") and hasText("Fixture Author") and hasClickAction()
            DesignCapture.awaitDisplayed(compose, resultRow)
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("Searching sources", substring = true).fetchSemanticsNodes().isEmpty()
            }
            compose.runOnUiThread {
                androidx.core.view.WindowInsetsControllerCompat(compose.activity.window, compose.activity.window.decorView)
                    .hide(androidx.core.view.WindowInsetsCompat.Type.ime())
            }
            DesignCapture.capture(compose, "libby-explore-results-light", resultRow, "Actual Explore results; synthetic sample catalogue record", ThemeMode.LIGHT, "libby-exact-title", captureScope = "full-screen")
            compose.onNode(resultRow).performClick()
            DesignCapture.awaitDisplayed(compose, hasText("Listen with Libby"))
            DesignCapture.capture(compose, "libby-catalog-details-top-light", hasText("Fixture River Journey"), "Actual catalogue book details; synthetic sample", ThemeMode.LIGHT, "libby-exact-title", captureScope = "full-screen")
            compose.onNode(hasText("Listen with Libby") and hasClickAction()).performScrollTo()
            DesignCapture.capture(compose, "libby-catalog-details-action-light", hasText("Listen with Libby"), "Actual catalogue details and Libby action; synthetic sample", ThemeMode.LIGHT, "libby-exact-title", captureScope = "full-screen")
            compose.onNode(hasText("Listen with Libby") and hasClickAction()).performClick()
            DesignCapture.awaitDisplayed(compose, hasText("Open title in Libby"))
            compose.onNodeWithText("Fixture River Journey").assertIsDisplayed()
            DesignCapture.capture(compose, "libby-explore-exact-title-light", hasText("Open title in Libby"), "Actual Explore to Libby; synthetic catalogue title; no lending request", ThemeMode.LIGHT, "libby-exact-title", captureScope = "full-screen")
            DesignCapture.pressBack()
            // Back from management restores the originating catalogue detail sheet.
            DesignCapture.awaitDisplayed(compose, hasText("Listen with Libby"))
            DesignCapture.pressBack()
            compose.waitUntil(15_000) { compose.onAllNodesWithText("Listen with Libby").fetchSemanticsNodes().isEmpty() }
            DesignCapture.awaitDisplayed(compose, hasText("Explore"))
            InstrumentationRegistry.getInstrumentation().context.assets.open("libby/part-1.mp3").use { input -> audio.outputStream().use { input.copyTo(it) } }
            runBlocking { app.library.dao.save(Book(id = sampleId, title = "Fixture River Journey", author = "Fixture Author",
                description = "Sample audiobook fixture with synthetic audio. Not a real library loan.", sourceId = "no.deichman.libby", sourceBookId = "${library.key}:42",
                tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), "Synthetic fixture tone", 2000)), durationMs = 2000, sizeBytes = audio.length())) }
            compose.onNode(hasText("Library") and hasClickAction()).performClick()
            compose.onNode(hasText("Library") and hasClickAction()).assertIsSelected()
            val savedRow = hasText("Fixture River Journey") and hasText("Fixture Author") and hasClickAction()
            DesignCapture.awaitDisplayed(compose, hasContentDescription("Sort library", substring = true))
            DesignCapture.awaitDisplayed(compose, savedRow)
            compose.onNodeWithContentDescription("Refresh book sources").assertDoesNotExist()
            compose.waitForIdle()
            DesignCapture.capture(compose, "libby-my-library-light", savedRow, "Actual My Library; same synthetic sample with valid local MP3", ThemeMode.LIGHT, "libby-exact-title", captureScope = "full-screen")
            // Library row/card opens details; its separate Play icon must not be selected.
            compose.onNode(savedRow).performClick()
            DesignCapture.awaitDisplayed(compose, hasContentDescription("Refresh book sources"))
            DesignCapture.capture(compose, "libby-saved-book-details-light", hasText("Fixture River Journey"), "Actual saved book details; same local synthetic recording", ThemeMode.LIGHT, "libby-exact-title", captureScope = "full-screen")
        } finally {
            runBlocking { app.library.dao.book(sampleId)?.let { app.library.dao.removeBook(it) } }
            audio.delete()
            if (before == null) installed.remove("no.deichman.libby") else installed["no.deichman.libby"] = before
            app.sources.selectDiscoverySources(enabled)
        }
    }

    @Test fun welcomeSourceActionsLight() {
        setup()
        val app = compose.activity.application as AudiobookApp
        compose.setContent { DesignComponent(ThemeMode.LIGHT) {
            WelcomeScreen(app, replay = true, onClose = {}, onAudible = {}, onPlayBook = {}, onDownloadBook = {})
        } }
        compose.onNodeWithText("Get started").performClick()
        compose.onNodeWithText("Change library").performScrollTo().assertIsDisplayed()
        DesignCapture.capture(compose, "welcome-sources-light", hasText("Change library"), "Actual Welcome replay source page; isolated installation", ThemeMode.LIGHT, "welcome", captureScope = "full-screen")
        compose.onNodeWithText("Change library").performClick()
        compose.onNodeWithText("Library name or city").assertIsDisplayed()
    }
}
