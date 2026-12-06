package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.ThemeMode
import app.mybooks.sources.CatalogBook
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class GoodreadsRatingLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun onlyRatingCountIsClickable() {
        var opened = 0
        compose.setContent { AppTheme(ThemeMode.DARK) { Surface { GoodreadsRating(4.1, 415198) { opened++ } } } }
        compose.onNodeWithText("Goodreads").assertHasNoClickAction()
        compose.onNodeWithContentDescription("4.1 out of 5 stars").assertHasNoClickAction()
        compose.onNodeWithText("4.1").assertHasNoClickAction()
        compose.onNodeWithText("on").assertDoesNotExist()
        compose.onNodeWithText("(415k)").assertIsDisplayed().assertHasClickAction().performClick()
        assertEquals(1, opened)
    }

    @Test fun ratingMetadataRowScreenshot() {
        val pkg = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        assumeTrue("Needs isolated redesign QA package (found $pkg).", pkg == "app.mybooks.redesignqa")
        val book = CatalogBook("qa", "qa-1", "QA Book", "QA Author", goodreadsRating = 4.3, goodreadsRatingCount = 114000,
            goodreadsUrl = "https://www.goodreads.com/book/show/1")
        compose.setContent { AppTheme(ThemeMode.DARK) {
            BookDetailSheet({}) {
                Column(Modifier.fillMaxSize().padding(24.dp)) {
                    Box(Modifier.testTag("rating-metadata")) { BookDetailFacts(listOf("Length" to "4 h 24 min", "Released" to "Apr 27, 2021"), book) }
                }
            }
        } }
        compose.onNodeWithText("Length").assertIsDisplayed()
        compose.onNodeWithText("Released").assertIsDisplayed()
        compose.onNodeWithText("(114k)").assertIsDisplayed()
        compose.onNodeWithText("(114k)").assertHasClickAction()
        compose.onNodeWithText("Goodreads").assertIsDisplayed()
        compose.waitForIdle()
        val bitmap = compose.onNodeWithTag("rating-metadata").captureToImage().asAndroidBitmap()
        val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "rating-metadata-row.png")
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        assertTrue(file.length() > 0)
    }
}
