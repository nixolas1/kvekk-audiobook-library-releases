package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.ThemeMode
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.goodreads.GoodreadsRelatedResult
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class GoodreadsRelatedUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val seed = CatalogBook("goodreads", "53205854", "Fugitive Telemetry", "Martha Wells")
    private val books = listOf(
        CatalogBook("goodreads", "232497556", "This Inevitable Ruin", "Matt Dinniman"),
        CatalogBook("goodreads", "32109569", "We Are Legion (We Are Bob)", "Dennis E. Taylor"),
        CatalogBook("goodreads", "22733729", "The Long Way to a Small, Angry Planet", "Becky Chambers"),
    )
    private fun show(installed: () -> Boolean = { true }, load: suspend (CatalogBook, Boolean) -> GoodreadsRelatedResult, onOpen: (CatalogBook) -> Unit = {}) {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        compose.setContent { AppTheme(ThemeMode.DARK) { Surface { Column(Modifier.fillMaxSize()) {
            Text("Similar to Fugitive Telemetry", Modifier.padding(24.dp), style = MaterialTheme.typography.titleLarge)
            GoodreadsRelatedScreen(seed, installed(), load, onOpen)
        } } } }
    }
    private fun capture(name: String) {
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(app.cacheDir, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    @Test fun liveInstalledSourceRendersRecommendations() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveGoodreads") == "true")
        var received: GoodreadsRelatedResult? = null
        show(load = { book, force -> app.sources.relatedGoodreads(book, force).also { received = it } })
        compose.waitUntil(60_000) { received != null }
        assertNull(received!!.warning)
        assertTrue(received!!.books.isNotEmpty())
        compose.onNodeWithText(received!!.books.first().title).assertIsDisplayed()
        val cover = compose.onNodeWithContentDescription("${received!!.books.first().title} cover", useUnmergedTree = true)
        compose.waitUntil(15_000) {
            val image = cover.captureToImage().asAndroidBitmap()
            val pixels = listOf(image.getPixel(image.width / 4, image.height / 4), image.getPixel(image.width * 3 / 4, image.height / 4), image.getPixel(image.width / 2, image.height * 3 / 4))
            image.recycle()
            pixels.distinct().size > 1
        }
        capture("goodreads-related-live")
    }
    @Test fun loadingThenProviderOrderAndBookSelection() {
        val gate = CompletableDeferred<GoodreadsRelatedResult>()
        var selected: CatalogBook? = null
        show(load = { _, _ -> gate.await() }, onOpen = { selected = it })
        compose.onNodeWithText("Loading Goodreads recommendations…").assertIsDisplayed()
        gate.complete(GoodreadsRelatedResult(books, checkedAt = 1792540800000))
        compose.waitUntil(5_000) { compose.onAllNodesWithText(books.first().title).fetchSemanticsNodes().isNotEmpty() }
        val first = compose.onNodeWithText(books[0].title).fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithText(books[1].title).fetchSemanticsNode().boundsInRoot
        assertTrue("Provider order must be retained", first.top < second.top || (first.top == second.top && first.left < second.left))
        capture("goodreads-related-results")
        compose.onNodeWithText(books[1].title).performClick()
        compose.runOnIdle { assertEquals(books[1], selected); assertNull(selected?.audioUrl) }
    }
    /** Artwork is test-only sample art, not claimed as provider cover evidence. */
    @Test fun populatedCoverWallFixtureKeepsFullTitlesAndListFallback() {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        fun art(name: String): String {
            val file = File(app.cacheDir, "cover-wall-$name")
            InstrumentationRegistry.getInstrumentation().context.assets.open("release-fixtures/$name").use { input -> file.outputStream().use { input.copyTo(it) } }
            return file.toURI().toString()
        }
        val samples = listOf(
            CatalogBook("goodreads", "sample-wave", "Sample · A Harbour of Stars", "Sample Author", coverUrl = art("wave.jpg")),
            CatalogBook("goodreads", "sample-orchard", "Sample · The Glass Orchard and the Long Road Home", "Sample Author", coverUrl = art("almond.jpg")),
            CatalogBook("goodreads", "sample-missing", "Sample · Missing cover", "Sample Author"),
        )
        var selected: CatalogBook? = null
        show(load = { _, _ -> GoodreadsRelatedResult(samples, checkedAt = 1792540800000, stale = true, warning = "Sample catalog · fixture artwork") }, onOpen = { selected = it })
        compose.waitUntil(5_000) { compose.onAllNodesWithText(samples.first().title).fetchSemanticsNodes().isNotEmpty() }
        capture("cover-wall-similar-sample-dark")
        compose.onNodeWithText(samples.first().title).performClick()
        assertEquals(samples.first(), selected)
        compose.onNodeWithText("Show list").performClick()
        compose.onNodeWithText(samples.first().title).assertIsDisplayed()
        compose.onNodeWithText("Show covers").performClick()
        compose.onNodeWithText(samples[1].title).assertExists()
    }
    @Test fun staleResultsRemainVisibleAndRefreshRetries() {
        var attempts = 0
        show(load = { _, force ->
            attempts++
            if (attempts == 1) GoodreadsRelatedResult(books, checkedAt = 1792540800000, stale = true, warning = "Goodreads is temporarily unavailable.")
            else { assertTrue(force); GoodreadsRelatedResult(books, checkedAt = 1792540800000) }
        })
        compose.onNodeWithText("Showing saved recommendations. Goodreads is temporarily unavailable.").assertIsDisplayed()
        compose.onNodeWithText(books[0].title).assertIsDisplayed()
        capture("goodreads-related-stale")
        compose.onNodeWithContentDescription("Refresh Goodreads recommendations").performClick()
        compose.waitUntil(5_000) { attempts == 2 }
        compose.onNodeWithText("Goodreads is temporarily unavailable.", substring = true).assertDoesNotExist()
    }
    @Test fun removedSourceClearsResultsAndDoesNotFetch() {
        val installed = mutableStateOf(true)
        var attempts = 0
        show(installed = { installed.value }, load = { _, _ -> attempts++; GoodreadsRelatedResult(books) })
        compose.onNodeWithText(books[0].title).assertIsDisplayed()
        compose.runOnIdle { installed.value = false }
        compose.onNodeWithText("Install the Goodreads source in Sources to see readers’ recommendations.").assertIsDisplayed()
        compose.onNodeWithText(books[0].title).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, attempts) }
    }
}
