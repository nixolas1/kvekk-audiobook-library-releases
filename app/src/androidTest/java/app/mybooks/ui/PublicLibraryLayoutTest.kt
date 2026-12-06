package app.mybooks.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.ThemeMode
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.PublicShelfBook
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.Rule
import java.io.File

class PublicLibraryLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun openGoodreadsTargetsSignInAndKeepsProfileInput() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        val app = compose.activity.application as app.mybooks.AudiobookApp
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val filter = android.content.IntentFilter(android.content.Intent.ACTION_VIEW).apply {
            addDataScheme("https"); addDataAuthority("www.goodreads.com", null)
            addDataPath("/user/sign_in", android.os.PatternMatcher.PATTERN_LITERAL)
        }
        val monitor = instrumentation.addMonitor(filter, android.app.Instrumentation.ActivityResult(0, null), true)
        try {
            compose.setContent { AppTheme(ThemeMode.DARK) { PublicLibrarySheet(app, "goodreads", "Goodreads", {}) } }
            compose.onNodeWithText("Profile URL or user ID").performTextReplacement("12345")
            compose.onNodeWithText("Open Goodreads").assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertEquals(1, monitor.hits)
            compose.onNodeWithText("12345").assertIsDisplayed()
        } finally { instrumentation.removeMonitor(monitor) }
    }
    @Test fun ownPublicProfileLoadsInRealImportSheet() {
        val profileId = InstrumentationRegistry.getArguments().getString("goodreadsProfile")
        assumeTrue(profileId != null && compose.activity.packageName == "app.mybooks.redesignqa")
        val app = compose.activity.application as app.mybooks.AudiobookApp
        compose.setContent { AppTheme(ThemeMode.DARK) { PublicLibrarySheet(app, "goodreads", "Goodreads", {}) } }
        compose.onNodeWithText("Profile URL or user ID").performTextReplacement(profileId!!)
        compose.onNodeWithText("Load shelf").performClick()
        compose.waitUntil(60_000) { compose.onAllNodesWithText("books loaded.", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Import ", substring = true) and hasClickAction()).assertIsDisplayed()
        compose.waitForIdle(); Thread.sleep(500)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.getExternalFilesDir(null), "goodreads-library-personal.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    @Test fun previewSelectionIsExplicitAndImportReachable() {
        val context = compose.activity
        assumeTrue(context.packageName == "app.mybooks.redesignqa")
        val items = listOf(
            PublicShelfBook(CatalogBook("goodreads", "fixture-1", "All Systems Red", "Martha Wells"), setOf("to-read")),
            PublicShelfBook(CatalogBook("goodreads", "fixture-2", "Project Hail Mary", "Andy Weir"), setOf("to-read")),
            PublicShelfBook(CatalogBook("goodreads", "fixture-3", "The Long Way to a Small, Angry Planet", "Becky Chambers"), setOf("to-read")),
        )
        var imported = 0
        compose.setContent { AppTheme(ThemeMode.DARK) {
            var selected by remember { mutableStateOf(items.map { it.book.id }.toSet()) }
            PublicLibraryContent("Goodreads", "12345", "to-read", items, selected, false,
                "3 books loaded. Choose which to add.", {}, {}, { selected = it }, {}, {}, { imported = selected.size })
        } }
        compose.onNodeWithText("Import 3 books").assertIsDisplayed()
        compose.onNodeWithText("All Systems Red").performClick()
        compose.onNodeWithText("Import 2 books").assertIsDisplayed()
        compose.onNodeWithText("All Systems Red").performClick()
        compose.onNodeWithText("Clear selection").performClick()
        compose.onNodeWithText("Import 0 books").assertIsNotEnabled()
        compose.onNodeWithText("Select all").performClick()
        compose.onNodeWithText("Import 3 books").performClick()
        assertEquals(3, imported)
        compose.waitForIdle(); Thread.sleep(400)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null), "goodreads-library-preview.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
