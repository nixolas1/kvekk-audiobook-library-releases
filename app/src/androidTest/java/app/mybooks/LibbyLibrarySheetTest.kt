package app.mybooks

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.ThemeMode
import app.mybooks.sources.libby.LibbyLibrary
import app.mybooks.ui.AppTheme
import app.mybooks.ui.LibbyLibrarySheet
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Isolated deterministic picker fixture: no provider requests, credentials, or saved settings. */
class LibbyLibrarySheetTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun liveLibrarySearchPreview() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveLibby") == "true")
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val selectedLibrary = app.sources.libbyLibrary.value
        compose.setContent { AppTheme(ThemeMode.DARK) {
            LibbyLibrarySheet(selectedLibrary, search = app.sources::searchLibbyLibraries,
                onSelect = {}, onDismiss = {})
        } }
        compose.onNodeWithText("Library name or city").performTextReplacement("New York")
        compose.onNodeWithText("Library name or city").performImeAction()
        compose.waitUntil(20_000) { compose.onAllNodesWithText("New York Public Library").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("New York Public Library").assertIsDisplayed()
        compose.onNodeWithText("Library name or city").assertIsNotFocused()
        compose.waitForIdle()
        Thread.sleep(350)
        Thread.sleep(350)
        val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.cacheDir, "libby-library-picker-live.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        screenshot.recycle()
    }

    @Test fun searchPickAndRecoverFromFailure() {
        val app = compose.activity.application
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val fixtureDir = File(app.cacheDir, "libby-library-picker-fixture").apply { mkdirs() }
        val current = LibbyLibrary("deichman", "Deichman")
        val other = LibbyLibrary("bergen", "Bergen Public Library")
        var picked: LibbyLibrary? = null
        var requests = 0
        var failNext = true
        compose.setContent {
            AppTheme(ThemeMode.LIGHT) {
                LibbyLibrarySheet(current, search = { query ->
                    requests++
                    when (query) {
                        "Oslo" -> listOf(current, current, other)
                        "failure" -> if (failNext) { failNext = false; error("Fixture failure") } else listOf(other)
                        else -> emptyList()
                    }
                }, onSelect = { picked = it }, onDismiss = {})
            }
        }
        compose.onNodeWithText("Search for your library by name or city.").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, requests) }
        compose.onNodeWithText("Library name or city").performTextReplacement("Oslo")
        compose.onNode(hasText("Search") and hasClickAction()).performClick()
        compose.onNodeWithText("Bergen Public Library").assertIsDisplayed()
        compose.onNodeWithText("Library name or city").assertIsNotFocused()
        compose.onAllNodesWithText("Deichman", substring = false).assertCountEquals(1)
        compose.waitForIdle()
        Thread.sleep(350)
        val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(fixtureDir, "libby-library-picker.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        screenshot.recycle()
        compose.onNode(hasText("Bergen Public Library") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(other, picked) }
        compose.onNodeWithText("Library name or city").performTextReplacement("missing")
        compose.onNodeWithText("Library name or city").performImeAction()
        compose.onNodeWithText("No libraries found. Try another name or nearby city.").assertIsDisplayed()
        compose.onNodeWithText("Library name or city").performTextReplacement("failure")
        compose.onNode(hasText("Search") and hasClickAction()).performClick()
        compose.onNodeWithText("Libraries could not be loaded. Try again.").assertIsDisplayed()
        compose.onNodeWithText("No libraries found. Try another name or nearby city.").assertDoesNotExist()
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithText("Bergen Public Library").assertIsDisplayed()
        compose.onNodeWithText("Library name or city").assertIsNotFocused()
        compose.onNodeWithText("Libraries could not be loaded. Try again.").assertDoesNotExist()
        compose.runOnIdle { assertEquals(4, requests) }
    }
}
