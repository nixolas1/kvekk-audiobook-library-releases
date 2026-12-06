package app.mybooks

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.material3.Surface
import androidx.compose.ui.unit.dp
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

class RelatedBooksSheetTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun authorSortingFollowingAndReturn() = fixture("Charles Stross", "related-author")
    @Test fun longAuthorHeader() = fixture("Charles Stross and a contributor with a particularly long display name", "related-author-long")
    @Test fun seriesFollowingAndReturn() = fixture("Fixture Series", "related-series", kind = "series")

    @Test fun seriesEditionsKeepGermanFirstAndOpenExactRecording() {
        val original = CatalogBook("fixture", "de-one", "Ein sehr langer erster Buchtitel mit weiteren Worten", "Author", series = "Fixture Series #1", language = "de", durationMs = 100)
        val alternate = original.copy(id = "en-one", title = "The first book", language = "en", durationMs = 200)
        val second = original.copy(id = "two", title = "Second book", series = "Fixture Series #2", language = "en")
        compose.runOnUiThread { compose.activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE }
        var opened: CatalogGroup? = null
        compose.setContent { AppTheme(ThemeMode.BLACK) { SeriesEditionList(listOf(second, alternate, original), onOpenBook = { opened = it }) } }
        compose.onNodeWithText("2 editions").performClick()
        compose.onNodeWithText("Deutsch").assertIsDisplayed()
        compose.onNode(hasText(original.title) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(100L, opened?.book?.durationMs); assertEquals("de", opened?.book?.language) }
        compose.onNodeWithContentDescription("Hide other editions").performClick()
        compose.onNodeWithText("2 editions").assertIsDisplayed()
        compose.runOnUiThread { compose.activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }

    @Test fun readLanguageAndEditionControlShareRowBelowLongTitle() {
        val original = CatalogBook("fixture", "english-recording", "A long book title that wraps across several lines without pushing the edition controls apart", "Author",
            series = "Fixture Series #1", language = "en", durationMs = 3_600_000)
        var recording by mutableStateOf(original)
        var expanded by mutableStateOf(false)
        var opened: CatalogGroup? = null
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface {
            SeriesEditionRow(recording, { opened = it }, isRead = false, editionCount = 2, expanded = expanded, onToggleEditions = { expanded = !expanded })
        } } }
        val unread = compose.onNodeWithText("Unread").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val language = compose.onNodeWithText("English").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val editions = compose.onNodeWithContentDescription("Show 2 editions").assertIsDisplayed().assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        val details = compose.onNode(hasText(original.title) and hasClickAction()).fetchSemanticsNode().boundsInRoot
        assertEquals(unread.center.y, language.center.y, 1f)
        assertEquals(unread.center.y, editions.center.y, 1f)
        assertTrue("Status controls belong below the book details", unread.top >= details.bottom)
        compose.onNodeWithContentDescription("Show 2 editions").performClick()
        compose.onNodeWithContentDescription("Hide other editions").assertIsDisplayed()
        compose.onNodeWithText("2 editions").assertIsDisplayed()
        compose.onNode(hasText(original.title) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals("en", opened?.book?.language); assertEquals(3_600_000L, opened?.book?.durationMs) }
        compose.runOnIdle { recording = original.copy(language = null) }
        compose.onNodeWithText("English").assertDoesNotExist()
        compose.onNodeWithText("Unread").assertIsDisplayed()
    }

    private fun fixture(name: String, screenshot: String, kind: String = "author") {
        val app = compose.activity.application
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val old = CatalogBook("fixture", "old", "Older recording", name, durationMs = 3_600_000, releaseDate = "2000-01-01")
        val recent = CatalogBook("fixture", "recent", "Recent recording", name, durationMs = 7_200_000, releaseDate = "2026-10-21")
        var opened: CatalogGroup? = null
        var dismissed = false
        compose.setContent {
            var following by remember { mutableStateOf(false) }
            AppTheme(ThemeMode.LIGHT) {
                RelatedBooksSheetContent(DiscoveryTarget(kind, name), listOf(old, recent), false, null, following,
                    { following = !following }, { dismissed = true }, { opened = it })
            }
        }
        compose.onNode(hasText(name, substring = false) and !hasClickAction()).assertIsDisplayed()
        compose.onNodeWithText("Follow $kind").performClick()
        compose.onNodeWithText("Unfollow $kind").assertIsDisplayed()
        compose.waitForIdle()
        val followedBitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.cacheDir, "$screenshot-following.png").outputStream().use { followedBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        followedBitmap.recycle()
        compose.onNodeWithText("Unfollow $kind").performClick()
        compose.onNodeWithText("Follow $kind").assertIsDisplayed()
        if (kind != "series") {
            compose.onNodeWithContentDescription("Sort books").performClick()
            compose.onNodeWithText("Release date: new to old").performClick()
        }
        compose.onNodeWithText("Released Oct 21, 2026").assertIsDisplayed()
        compose.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.cacheDir, "$screenshot.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        compose.onNode(hasText("Recent recording") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(recent, opened?.book) }
        compose.onNodeWithContentDescription("Back to book details").performClick()
        compose.runOnIdle { assertTrue(dismissed) }
    }
}
