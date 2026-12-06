package app.mybooks

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.sources.*
import app.mybooks.ui.*
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File

class SeriesSheetContextTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun actualSeriesSheetKeepsUnreadLanguageAndEditionControlTogether() {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.dialqa")
        val art = File(app.cacheDir, "series-sample-art.jpg")
        InstrumentationRegistry.getInstrumentation().context.assets.open("release-fixtures/almond.jpg").use { input -> art.outputStream().use(input::copyTo) }
        val first = CatalogBook("audible", "sample-en", "Sample · The First Journey Beyond the Last Familiar Shore", "Sample Writer", series = "Sample Saga #1", language = "en", durationMs = 3_600_000, coverUrl = art.toURI().toString())
        val alternate = first.copy(id = "sample-z-de", language = "de", durationMs = 7_200_000)
        val second = first.copy(id = "sample-two", title = "Sample · The Returning Voyage", series = "Sample Saga #2")
        var opened: CatalogGroup? = null
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(24.dp)) { Text("Library · sample book details", style = MaterialTheme.typography.headlineSmall) }
            RelatedBooksSheetContent(DiscoveryTarget("series", "Sample Saga"), listOf(first, alternate, second), false, null, true, {}, {}, { opened = it },
                undoNotice = { Text("Sample recordings and artwork · offline fixture", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.labelSmall) })
        } } }
        compose.waitUntil(10_000) { runCatching {
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("Show 2 editions"))
        }.isSuccess }
        DesignCapture.awaitDisplayed(compose, hasContentDescription("Show 2 editions"))
        compose.onAllNodesWithText("Unread").onFirst().assertIsDisplayed()
        compose.onAllNodesWithText("English").onFirst().assertIsDisplayed()
        DesignCapture.capture(compose, "series-sheet-status-row", hasContentDescription("Show 2 editions"), "actual series sheet; sample long title, English, unread and two recordings", ThemeMode.LIGHT, "series-status-row")
        compose.onNodeWithContentDescription("Show 2 editions").performClick()
        compose.onNodeWithContentDescription("Hide other editions").assertIsDisplayed()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Deutsch"))
        compose.onNodeWithText("Deutsch").assertIsDisplayed()
        compose.onAllNodes(hasText(alternate.title) and hasClickAction()).onLast().performClick()
        compose.runOnIdle { assertEquals("de", opened?.book?.language); assertEquals(7_200_000L, opened?.book?.durationMs) }
    }
}
