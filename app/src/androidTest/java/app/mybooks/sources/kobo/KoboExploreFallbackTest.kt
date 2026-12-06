package app.mybooks.sources.kobo

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.design.DesignComponent
import app.mybooks.sources.*
import app.mybooks.ui.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Actual Explore search wiring with a deterministic public-store rejection; no network or purchase. */
class KoboExploreFallbackTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun rejectedExploreSearchOpensOfficialBrowserWithSubmittedQueryIntact() {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val requests = mutableIntStateOf(0)
        val opened = mutableListOf<String>()
        val uri = object : UriHandler { override fun openUri(uri: String) { opened += uri } }
        compose.setContent { CompositionLocalProvider(LocalUriHandler provides uri) {
            DesignComponent(ThemeMode.DARK) {
                DiscoveryHome(app, listOf(SourceInfo("kobo", "Kobo", "", true)), emptyList(), emptyList(),
                    onSave = {}, onFollow = {}, onFollowSeries = {}, onUnfollow = {}, onDownload = {}, onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {},
                    searchRequest = requests.intValue, loadCached = { emptyMap() }, load = { _, _, _ -> DiscoveryResult(emptyList()) },
                    loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), mapOf("kobo" to KoboSource.SEARCH_UNAVAILABLE), 0) })
            }
        } }
        compose.runOnIdle { requests.intValue++ }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Search title, author or series").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput("Automatic Noodle & Annalee Newitz")
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Couldn't check: Kobo").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Search Kobo in browser").assertDoesNotExist()
        compose.onNodeWithText("Kobo").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Search Kobo in browser").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Search Kobo in browser").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(KoboSource.searchUrl("Automatic Noodle & Annalee Newitz")), opened) }
    }
}
