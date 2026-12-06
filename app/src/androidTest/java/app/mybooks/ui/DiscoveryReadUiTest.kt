package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.Book
import app.mybooks.data.DiscoveryResult
import app.mybooks.data.Follow
import app.mybooks.data.ThemeMode
import app.mybooks.sources.CatalogBook
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Deterministic, isolated QA fixture. Never runs against the real app package. */
class DiscoveryReadUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val prefix = "Discovery read fixture"
    private val author = "$prefix author"
    private val series = "$prefix saga"
    private val first = CatalogBook("fixture", "read-first", "$prefix first", author, series = "$series #1")
    private val next = CatalogBook("fixture", "read-next", "$prefix next", author, series = "$series #2")
    private val longTitle = "$prefix: A very long journey through distant kingdoms and forgotten libraries"
    private val recommendation = CatalogBook("fixture", "read-recommendation", longTitle, author)
    private fun app() = (compose.activity.application as AudiobookApp).also {
        assumeTrue(it.packageName == "app.mybooks.redesignqa")
    }

    @After fun cleanOwnedBooks() {
        val app = compose.activity.application as AudiobookApp
        if (app.packageName == "app.mybooks.redesignqa") runBlocking {
            app.library.dao.allBooks().filter { it.title.startsWith(prefix) }.forEach { app.library.dao.removeBook(it) }
        }
    }

    @Test fun emptyLibraryShowsDiscoveryGuidance() {
        val app = app()
        show(app, emptyList(), emptyList())
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Make this shelf yours").fetchSemanticsNodes().isNotEmpty() }
        capture(app, "discovery-read-empty")
    }

    @Test fun readRecommendationAndSelectWholeSeries() {
        val app = app()
        runBlocking { app.library.dao.save(Book(id = "discovery-read-fixture-first", title = first.title,
            author = author, series = first.series, finished = true)) }
        show(app, listOf(first, next, recommendation), listOf(Follow("author", author)))
        reveal(longTitle).assertIsDisplayed()
        capture(app, "discovery-read-populated-long-title")
        compose.onNodeWithContentDescription("Options for $longTitle").performClick()
        compose.onNodeWithText("Not interested").assertIsDisplayed()
        capture(app, "discovery-read-options")
        compose.onNodeWithText("Mark read").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(longTitle).fetchSemanticsNodes().isEmpty() }
        reveal(next.title)
        compose.onNodeWithContentDescription("Options for ${next.title}").performClick()
        compose.onNodeWithText("Mark series read…").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Checking for more books…").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Mark books read").assertIsDisplayed()
        capture(app, "discovery-read-series-selection")
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(next.title).fetchSemanticsNodes().isEmpty() }
    }

    private fun show(app: AudiobookApp, candidates: List<CatalogBook>, follows: List<Follow>) {
        compose.setContent {
            val persisted by app.library.books.collectAsState(initial = emptyList())
            val saved = persisted.filter { it.title.startsWith(prefix) }
            AppTheme(ThemeMode.DARK) { Surface {
                DiscoveryHome(app, emptyList(), saved, follows, onSave = {}, onFollow = {}, onFollowSeries = {},
                    onUnfollow = {}, onDownload = {}, onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {},
                    loadCached = { emptyMap() }, load = { _, _, _ -> DiscoveryResult(candidates, checkedAt = 1) })
            } }
        }
    }

    private fun reveal(text: String): SemanticsNodeInteraction {
        compose.waitUntil(15_000) {
            runCatching { compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text)) }.isSuccess
        }
        return compose.onNodeWithText(text)
    }

    private fun capture(app: AudiobookApp, name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        try {
            File(app.cacheDir, "$name.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        } finally { bitmap.recycle() }
    }
}
