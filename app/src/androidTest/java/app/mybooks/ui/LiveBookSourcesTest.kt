package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.ThemeMode
import app.mybooks.sources.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Explicit live metadata check; excluded from ordinary offline test runs. Never downloads audio. */
class LiveBookSourcesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun fugitiveTelemetryShowsAbbAndLibbyOffers() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(instrumentation.targetContext.packageName == "app.mybooks.redesignqa")
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveSources") == "true")
        val app = compose.activity.application as AudiobookApp
        val seed = CatalogBook("fixture", "fugitive", "Fugitive Telemetry", "Martha Wells", series = "The Murderbot Diaries #6")
        val sources = app.sources.sources.value
        compose.setContent {
            AppTheme(ThemeMode.DARK) {
                BookDetailSheet({}) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Text(seed.title)
                        BookSourcesAndNext(app, CatalogGroup(catalogWorkKey(seed), seed, emptyList()),
                            sources, emptyList(), {}, {}, {}, {}, {})
                    }
                }
            }
        }
        compose.waitUntil(60_000) {
            compose.onAllNodesWithText("ABB").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText("Libby").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Libby").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("ABB").onFirst().performScrollTo().assertIsDisplayed()
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        File(app.cacheDir, "fugitive-telemetry-sources.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }
}
