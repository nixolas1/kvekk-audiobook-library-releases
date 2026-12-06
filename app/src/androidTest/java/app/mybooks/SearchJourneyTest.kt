package app.mybooks

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.sources.*
import app.mybooks.ui.*
import org.junit.*
import org.junit.Assume.assumeTrue

/** Dedicated Search, using an offline catalog; never writes library or taste. */
class SearchJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val request = mutableIntStateOf(0)
    private val result = CatalogBook("audible", "B0SAMPLE", "Sample · A Distant Shore", "Sample Writer", sourceUrl = "https://www.audible.com/pd/B0SAMPLE")
    private fun await(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun show() {
        assumeTrue(app.packageName == "app.mybooks.dialqa")
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            CompositionLocalProvider(LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(emptyList(), emptyMap(), 0) }) {
                DiscoveryHome(app, listOf(SourceInfo("audible", "Audible sample catalog", "", true)), emptyList(), emptyList(),
                    onSave = {}, onFollow = {}, onFollowSeries = {}, onUnfollow = {}, onDownload = {}, onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {},
                    searchRequest = request.intValue, loadCached = { emptyMap() }, load = { _, _, _ -> DiscoveryResult(emptyList()) },
                    loadCatalog = { query, _, _, _ -> CatalogSearchBatch(if (query == "shore") listOf(result) else emptyList(), emptyMap(), 0) })
            }
        } } }
    }
    @Test fun magnifierSearchSubmissionDetailAndBackRestoreEachOrigin() {
        show()
        await("For you")
        compose.runOnIdle { request.intValue++ }
        await("Search title, author or series")
        compose.onAllNodesWithText("For you").assertCountEquals(0)
        compose.onAllNodesWithText("Rate books you’ve finished").assertCountEquals(0)
        compose.onNode(hasSetTextAction()).performTextInput("shore")
        compose.onNode(hasSetTextAction()).performImeAction()
        await(result.title)
        compose.onNodeWithText(result.title).performClick()
        await("By")
        DesignCapture.pressBack()
        await("shore")
        compose.onNodeWithContentDescription("Back from search").performClick()
        await("For you")
        compose.onNodeWithText("Explore").performClick()
        await("Rate books you’ve finished")
        compose.runOnIdle { request.intValue++ }
        compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.waitUntil(5_000) { androidx.core.view.ViewCompat.getRootWindowInsets(compose.activity.window.decorView)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) != true }
        DesignCapture.pressBack()
        await("Rate books you’ve finished")
    }
}
