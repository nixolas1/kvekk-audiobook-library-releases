@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.mybooks

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.design.DesignCapture
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import app.mybooks.data.*
import app.mybooks.sources.*
import app.mybooks.ui.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File

/** Only fake keys, in the isolated package. Saving never calls a recommendation provider. */
class LibraryThingConnectionUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private var owned = false
    @After fun cleanup() { if (owned && app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa")) runBlocking { app.libraryThing.disconnect() } }
    private fun awaitText(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    @Test fun sourceGroupsAndPersonalKeyLinkAreClearAndSafe() {
        assumeTrue(app.packageName == "app.mybooks.dialqa")
        assumeTrue(!app.libraryThing.state.value.configured)
        var openedUri: String? = null
        val sampleSources = listOf(
            SourceInfo("goodreads", "Goodreads", "", true), SourceInfo("org.openlibrary.metadata", "Open Library", "", false),
            SourceInfo("no.deichman.libby", "Libby", "", false), SourceInfo("audible", "Audible", "", true),
            SourceInfo("org.archive.librivox", "LibriVox", "", false))
        compose.setContent { AppTheme(ThemeMode.LIGHT) {
            CompositionLocalProvider(LocalUriHandler provides object : UriHandler { override fun openUri(uri: String) { openedUri = uri } }) {
                Scaffold(topBar = { TopAppBar(title = { Text("Sources") }) }, bottomBar = {
                    NavigationBar { listOf("Library", "Discover", "Profile").forEach { NavigationBarItem(it == "Profile", {}, icon = { Text(it) }) } }
                }) { padding -> Column(Modifier.padding(padding)) {
                    Text("Sample source connections · offline fixture", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.labelSmall)
                    SourcesScreen(sampleSources, emptyList(), nativeUi = emptyMap(), sourceKinds = mapOf("org.openlibrary.metadata" to "metadata"), onManage = {},
                        canChooseLibbyLibrary = false, onChooseLibbyLibrary = {}, onSignIn = {}, onSignOut = {}, onSyncAudible = {},
                        publicLibrarySources = emptySet(), onPublicLibrary = {}, onMarketplace = {}, onInstall = {}, onRemove = {})
                } }
            }
        } }
        awaitText("Audiobook sources")
        compose.onNodeWithText("Beta").assertIsDisplayed()
        DesignCapture.capture(compose, "sources-audiobook-first", hasText("Audiobook sources"), "sample source rows, audiobook section first", ThemeMode.LIGHT, "sources-grouping")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Open Library"))
        compose.onNodeWithText("LibraryThing").assertIsDisplayed()
        val libraryThingTop = compose.onNodeWithText("LibraryThing").fetchSemanticsNode().boundsInRoot.top
        val openLibraryTop = compose.onNodeWithText("Open Library").fetchSemanticsNode().boundsInRoot.top
        assertTrue("LibraryThing appears before Open Library", libraryThingTop < openLibraryTop)
        DesignCapture.capture(compose, "sources-metadata-helpers", hasText("Open Library"), "sample metadata helpers with LibraryThing immediately before Open Library", ThemeMode.LIGHT, "sources-grouping")
        compose.onNodeWithText("LibraryThing").performClick()
        compose.onNodeWithTag("librarything-key").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        compose.onNodeWithText("Personal API key").assertIsDisplayed()
        compose.onNodeWithText("Get a personal API key").performClick()
        assertEquals("https://www.librarything.com/developer/tokens", openedUri)
        compose.onNodeWithTag("librarything-key").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        // A secure key dialog is intentionally excluded from screenshot artifacts.
        var secureWindow = false
        compose.runOnUiThread {
            secureWindow = android.view.inspector.WindowInspector.getGlobalWindowViews().any { view ->
                (view.layoutParams as? android.view.WindowManager.LayoutParams)?.flags?.and(android.view.WindowManager.LayoutParams.FLAG_SECURE) == android.view.WindowManager.LayoutParams.FLAG_SECURE
            }
        }
        assertTrue("Personal key editor retains secure window protection", secureWindow)
        compose.onNodeWithText("Done").performClick()
        assertFalse(app.libraryThing.state.value.configured)
    }
    @Test fun sourcesSecureKeySaveDisableReplaceForgetAndPickerAvailability() {
        assumeTrue(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa"))
        assumeTrue("Preserve any pre-existing connection", !app.libraryThing.state.value.configured)
        var calls = 0
        val suggested = CatalogBook("librarything", "fixture-result", "Sample LibraryThing recommendation", "Sample Writer")
        val session = PickBooksSession("Sample connection · fake key").also {
            it.feed = PickBooksFeed(PickFeedProvider { _, _, _ -> calls++; PickFeedBatch(listOf(suggested)) }, pageSize = 18)
        }
        val explore = mutableStateOf(false)
        compose.setContent { AppTheme(ThemeMode.DARK) { Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column {
                Row(Modifier.padding(horizontal = 24.dp)) {
                    TextButton(onClick = { explore.value = false }) { Text("Sources") }
                    TextButton(onClick = { explore.value = true }) { Text("Explore") }
                }
                if (!explore.value) SourcesScreen(emptyList(), emptyList(), nativeUi = emptyMap(), sourceKinds = emptyMap(), onManage = {},
                    canChooseLibbyLibrary = false, onChooseLibbyLibrary = {}, onSignIn = {}, onSignOut = {}, onSyncAudible = {},
                    publicLibrarySources = emptySet(), onPublicLibrary = {}, onMarketplace = {}, onInstall = {}, onRemove = {})
                else DiscoverScreen(app, emptyList(), emptyList(), emptyList(), {}, {}, {}, pickerSession = session,
                    loadTopics = { BrowseTopicsBatch(emptyList(), emptyMap()) }, loadExploreMetadata = { emptyList() },
                    loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) },
                    loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) })
            }
        } } }
        compose.onNodeWithText("LibraryThing").performClick()
        compose.onNodeWithTag("librarything-key").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        compose.onNodeWithTag("librarything-key").performTextInput("fake-personal-key-for-isolated-ui-test")
        owned = true
        compose.onNodeWithText("Save key").performClick()
        awaitText("Personal key added")
        compose.onNodeWithTag("librarything-key").assertDoesNotExist()
        assertEquals("Saving must not spend provider quota", 0, calls)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.getExternalFilesDir(null), "librarything-saved-status.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val enabled = compose.onNodeWithContentDescription("Use LibraryThing recommendations")
        enabled.assertIsOn().performClick()
        compose.waitUntil(10_000) { !app.libraryThing.state.value.enabled }
        enabled.assertIsOff().performClick()
        compose.waitUntil(10_000) { app.libraryThing.state.value.enabled }
        compose.onNodeWithText("Replace key").performClick()
        compose.onNodeWithTag("librarything-key").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        compose.onNodeWithTag("librarything-key").performTextInput("fake-replacement-for-isolated-ui-test")
        compose.onNodeWithText("Save key").performClick()
        awaitText("Personal key added")
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Explore").performClick()
        compose.onNodeWithText("Rate books you’ve finished").performClick()
        compose.waitUntil(10_000) { session.feed!!.state.value.books.any { it.sourceId == "librarything" } }
        assertTrue("Enabled connection accepts LibraryThing recommendations in the feed", calls > 0)
        compose.onNodeWithContentDescription("Back to Explore").performClick()
        compose.onNodeWithText("Sources").performClick()
        compose.onNodeWithText("LibraryThing").performClick()
        compose.onNodeWithText("Forget key").performClick()
        compose.waitUntil(10_000) { !app.libraryThing.state.value.configured }
        compose.onNodeWithTag("librarything-key").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
    }
}
