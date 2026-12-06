package app.mybooks

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.ThemeMode
import app.mybooks.ui.AppTheme
import app.mybooks.ui.DiscoveryBookRow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Shared Explore/Next in series row, normal text size; no library mutations or network. */
class DiscoveryBookRowUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun lightSeriesAboveAuthorAndStandaloneHasNoInventedSeries() = verify(ThemeMode.LIGHT, "light")
    @Test fun darkLongSeriesAboveAuthorAndRowActionsRemainAvailable() = verify(ThemeMode.DARK, "dark")

    private fun verify(theme: ThemeMode, label: String) {
        val series = "The Remarkably Long Chronicle of the Faraway Kingdom and Its Wandering Scholars #12"
        var opened = false
        var options = false
        compose.setContent {
            AppTheme(theme) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.safeDrawingPadding().widthIn(max = 390.dp)) {
                        DiscoveryBookRow("The next adventure", series, "A Long Author Name", null,
                            "Next unread in the known order", "12 h 30 min", onClick = { opened = true }, trailing = {
                                TextButton(onClick = { options = true }) { Text("Options") }
                            })
                        DiscoveryBookRow("A standalone book", null, "Standalone Author", null,
                            "Audible", "8 h", onClick = {})
                    }
                }
            }
        }
        fun bounds(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        // A missing-cover placeholder repeats the title. The actual text-column title is rightmost.
        val titleBounds = compose.onAllNodesWithText("The next adventure", useUnmergedTree = true)
            .fetchSemanticsNodes().maxBy { it.boundsInRoot.left }.boundsInRoot
        val seriesBounds = bounds(series)
        val authorBounds = bounds("A Long Author Name")
        assertEquals("Title and series share the text-column alignment", titleBounds.left, seriesBounds.left, 1f)
        assertTrue("Series follows the title", titleBounds.bottom <= seriesBounds.top)
        assertTrue("Series precedes the author", seriesBounds.bottom <= authorBounds.top)
        assertTrue("Long series wraps within its row", seriesBounds.height > authorBounds.height)
        compose.onNodeWithText("Standalone Author", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Unknown series", useUnmergedTree = true).assertDoesNotExist()
        compose.onNode(hasClickAction() and hasText(series)).performClick()
        compose.runOnIdle { assertTrue(opened) }
        compose.onNodeWithText("Options").performClick()
        compose.runOnIdle { assertTrue(options) }
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        File(compose.activity.getExternalFilesDir(null), "discovery-series-hierarchy-$label.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }
}
