package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.CatalogSearchBatch
import app.mybooks.data.DiscoveryResult
import org.junit.Rule
import org.junit.Test
import org.junit.Assume.assumeTrue
import java.io.File

class DiscoverHeaderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun emptyLibrarySearchFromHeader() = checkSearch(emptyList(), "empty")
    @Test fun populatedLibrarySearchFromHeader() = checkSearch(listOf(Book(title = "Fugitive Telemetry", author = "Martha Wells")), "populated")

    private fun checkSearch(saved: List<Book>, suffix: String) {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val session = ExploreSearchSession()
        compose.setContent { AppTheme(ThemeMode.DARK) { Surface {
            var request by remember { mutableIntStateOf(0) }
            Column(Modifier.fillMaxSize()) {
                if (session.activeQuery.isNotBlank()) DiscoverSearchTopBar(session) else DiscoverTopBar { request++ }
                DiscoveryHome(app, emptyList(), saved, emptyList(), onSave = {}, onFollow = {}, onFollowSeries = {},
                    onUnfollow = {}, onDownload = {}, onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {},
                    exploreSearchSession = session, searchRequest = request, loadCached = { emptyMap() },
                    load = { _, _, _ -> DiscoveryResult(emptyList(), checkedAt = 1) },
                    loadCatalog = { term, _, _, _ -> CatalogSearchBatch(
                        if (term == "Murderbot") listOf(CatalogBook("audible", "fixture", "Fugitive Telemetry", "Martha Wells")) else emptyList(), emptyMap(), 0) })
            }
        } } }
        compose.waitForIdle()
        capture(app, "discover-header-$suffix")
        compose.onNodeWithContentDescription("Search all books").performClick()
        compose.onNode(hasSetTextAction()).assertIsFocused().performTextInput("Murderbot")
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.waitUntil(10_000) { session.activeQuery == "Murderbot" }
        compose.onNodeWithText("Fugitive Telemetry").assertIsDisplayed()
        capture(app, "discover-search-$suffix")
        compose.onNodeWithText("Following").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back to Explore").performClick()
        compose.waitUntil(10_000) { session.activeQuery.isBlank() }
        compose.onNodeWithText("Following").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
    }
    private fun capture(app: AudiobookApp, name: String) {
        compose.waitForIdle()
        File(app.cacheDir, "$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
