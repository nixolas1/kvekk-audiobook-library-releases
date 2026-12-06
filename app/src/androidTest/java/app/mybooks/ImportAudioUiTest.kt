package app.mybooks

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.*
import app.mybooks.ui.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Standalone import UI fixtures; library persistence is covered by FolderImportTest. */
class ImportAudioUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private fun screenshot(name: String) {
        compose.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(compose.activity.getExternalFilesDir(null), "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    @Test fun choiceExplainsBookFolderAndKeepsIndividualFiles() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        var folders = 0; var files = 0
        compose.setContent { AppTheme(ThemeMode.DARK) { Surface(Modifier.fillMaxSize()) {
            ImportAudioSheet({ folders++ }, { files++ }, {})
        } } }
        compose.onNodeWithText("Choose book folder").assertIsDisplayed()
        compose.onNodeWithText("Choose individual files").assertIsDisplayed()
        screenshot("import-method-choice")
        compose.onNodeWithText("Choose book folder").performClick()
        compose.runOnIdle { assertEquals(1, folders); assertEquals(0, files) }
    }
    @Test fun reviewSupportsLongTitleAndMissingParentAuthor() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        val title = "Volume 9 Unintended Cultivator: A very long audiobook title for a compact phone"
        val preview = FolderImportPreview(Book(title = title, tracks = listOf(AudioTrack("file:///part2.wav", "Part 2.wav"), AudioTrack("file:///part10.wav", "Part 10.wav"))), "content://fixture/book")
        var result: Pair<String, String>? = null
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface(Modifier.fillMaxSize()) {
            FolderImportReview(preview, { t, a -> result = t to a }, {})
        } } }
        compose.onNodeWithText("Book title").assertIsDisplayed()
        compose.onNodeWithText("Author").performTextInput("Fixture Author")
        screenshot("import-review-long-title")
        compose.onNodeWithText("Import book", substring = false).performClick()
        compose.runOnIdle { assertEquals(title to "Fixture Author", result) }
    }
}
