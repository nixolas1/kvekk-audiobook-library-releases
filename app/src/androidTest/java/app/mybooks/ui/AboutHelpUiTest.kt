package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.ThemeMode
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class AboutHelpUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun diagnosticsShowsModelAndLoadedSourcesWithoutEvidenceInventory() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        val app = compose.activity.application as AudiobookApp
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            AboutHelpScreen(app.sources.supportDiagnostics(), app.sources.loadProblems.size)
        } } }
        compose.onNodeWithText("Copy").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Device:", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Plugins", substring = true).assertIsDisplayed()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.getExternalFilesDir(null), "about-diagnostics.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
        compose.onNodeWithText("Open notices on GitHub").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Incomplete evidence", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Evidence inventory", substring = true).assertDoesNotExist()
    }
}
