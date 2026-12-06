package app.mybooks

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.Book
import app.mybooks.playback.PlaybackConnection
import app.mybooks.data.ThemeMode
import app.mybooks.ui.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Isolated-package regression coverage for long chapter lists and sheet exit controls. */
class PlayerSheetRegressionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private fun shot(name: String) {
        compose.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(compose.activity.getExternalFilesDir(null), "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }
    private val rows = List(180) { ChapterRow(it, "Chapter ${it + 1}: A long journey through the listening library", 60_000, it * 60_000L, 0, it * 60_000L) }

    @Test fun lateCurrentChapterIsVisibleAndListScrollDoesNotDismiss() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        var open by mutableStateOf(true)
        compose.setContent { AppTheme(ThemeMode.LIGHT) {
            if (open) ChapterSheet(rows, 173, false, { open = false }, {})
        } }
        compose.onNode(hasStateDescription("Current chapter")).assertIsDisplayed()
        compose.onNodeWithContentDescription("Close chapters").assertIsDisplayed()
        shot("chapters-current-near-end")
        compose.onNodeWithTag("chapter-sheet-list").performTouchInput { swipeUp() }
        compose.runOnIdle { assertTrue(open) }
        compose.onNodeWithContentDescription("Close chapters").performClick()
        compose.runOnIdle { assertFalse(open) }
    }

    @Test fun expandedChapterHeaderCanDismissWhileListIsScrolled() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        var open by mutableStateOf(true)
        compose.setContent { AppTheme(ThemeMode.DARK) {
            if (open) ChapterSheet(rows, 149, false, { open = false }, {})
        } }
        compose.onNodeWithTag("chapter-sheet-list").performTouchInput { swipeUp() }
        compose.onNodeWithTag("chapter-sheet-header", useUnmergedTree = true).performTouchInput {
            swipe(Offset(width * .35f, height * .4f), Offset(width * .35f, height * .4f + 220f), 400)
        }
        compose.runOnIdle { assertFalse(open) }
    }

    @Test fun finishedLegacyTitleHasCleanCenteredDetails() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        val app = compose.activity.application as AudiobookApp
        val book = Book(id = "finished-legacy-title-fixture", title = "Portal to Nova Roma: Empire: null",
            author = "J. R. Mathews", sourceId = "audible.owned", sourceBookId = "B0HM22BDVD", finished = true)
        kotlinx.coroutines.runBlocking { app.library.dao.save(book) }
        lateinit var connection: PlaybackConnection
        compose.runOnUiThread { connection = PlaybackConnection(app) }
        try {
            compose.setContent { MyAudiobooks(app, connection) }
            compose.waitUntil(10_000) { compose.onAllNodesWithText(book.title).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(book.title).performClick()
            compose.onNodeWithContentDescription("Drag handle").assertIsDisplayed()
            compose.onAllNodesWithText("Portal to Nova Roma: Empire").onFirst().assertIsDisplayed()
            // The library card remains composed behind the modal; inspect non-clickable detail text.
            compose.onNode(hasText(book.title) and !hasClickAction()).assertDoesNotExist()
            compose.onNode(hasText("Finished") and !hasClickAction()).assertIsDisplayed()
            shot("finished-details-legacy-title")
        } finally {
            compose.runOnUiThread { connection.stop(); connection.release() }
            kotlinx.coroutines.runBlocking { app.library.dao.removeBook(book) }
        }
    }

    @Test fun speedPresetsAreCenteredAndSelectStoredSpeed() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        var speed by mutableFloatStateOf(1f)
        compose.setContent { AppTheme(ThemeMode.LIGHT) {
            PlaybackSpeedSheet(speed, false, { speed = it }, {}, {})
        } }
        compose.onNodeWithText("0.05× steps").assertDoesNotExist()
        compose.onNode(hasText("1.5×") and hasClickAction()).performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(1.5f, speed, 0f) }
        shot("speed-presets-centered")
    }
}
