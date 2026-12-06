package app.mybooks

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.unit.dp
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.ThemeMode
import app.mybooks.sources.*
import app.mybooks.ui.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Deterministic source exploration; no library writes, provider requests or account access. */
class SourceResultsSheetTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun unmatchedAbbResultsStayDirectlyAccessible() {
        val app = compose.activity.application
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        var opened = false
        compose.setContent {
            AppTheme(ThemeMode.BLACK) {
                androidx.compose.foundation.layout.Column(
                    androidx.compose.ui.Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)
                        .statusBarsPadding().padding(24.dp),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp),
                ) {
                    androidx.compose.material3.Text("Sources", style = androidx.compose.material3.MaterialTheme.typography.titleLarge)
                    UnmatchedSourceResultsCard(SourceInfo("audiobookbay", "AudiobookBay", "", false), 6) { opened = true }
                }
            }
        }
        compose.onNodeWithText("AudiobookBay").assertIsDisplayed()
        compose.onNodeWithText("6 results · No confirmed match").assertIsDisplayed()
        compose.onNodeWithText("Show results").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(opened) }
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.cacheDir, "abb-visible-results.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test fun exploreBestMatchesAndBroadenQuery() {
        val app = compose.activity.application
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val exact = CatalogBook("fixture", "exact", "Dune", "Frank Herbert", narrator = "Recording reader")
        val loose = CatalogBook("fixture", "bundle", "Dune collection", "Frank Herbert", narrator = "Bundle reader")
        var opened: CatalogGroup? = null
        var lastQuery: String? = null
        compose.setContent {
            AppTheme(ThemeMode.LIGHT) {
                SourceResultsSheet(SourceInfo("fixture", "Fixture audio source", "", false), "Dune", "Frank Herbert", emptyList(),
                    search = { query ->
                        lastQuery = query
                        CatalogSearchBatch(if (query == "Dune") listOf(loose, exact) else emptyList(),
                            if (query == "unavailable") mapOf("fixture" to "Source unavailable") else emptyMap(), 0)
                    }, onDismiss = {}, onOpenBook = { opened = it })
            }
        }
        compose.onNodeWithText("Best match").assertIsDisplayed()
        compose.onNodeWithText("Dune collection").assertIsDisplayed()
        compose.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.cacheDir, "source-results-best-match.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        compose.onNode(hasText("Dune collection") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(loose, opened?.book); assertEquals(listOf(loose), opened?.offers) }
        // The sheet opens prefilled, so the field is found by its accessible name, not a placeholder.
        val field = compose.onNodeWithContentDescription("Search Fixture audio source")
        field.assertTextEquals("Dune", includeEditableText = true)
        field.performTextReplacement("Herbert")
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNodeWithText("No results for “Herbert”.").assertIsDisplayed()
        compose.onNodeWithText("Best match").assertDoesNotExist()
        compose.runOnIdle { assertEquals("Herbert", lastQuery) }
        field.assertIsNotFocused()
        // A shorter-search suggestion submits itself.
        compose.onNode(hasText("Frank Herbert") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals("Frank Herbert", lastQuery) }
        compose.onNodeWithText("No results for “Frank Herbert”.").assertIsDisplayed()
        field.performTextReplacement("unavailable")
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNodeWithText("Source unavailable").assertIsDisplayed()
        compose.onNodeWithText("No results for “unavailable”.").assertDoesNotExist()
    }
}
