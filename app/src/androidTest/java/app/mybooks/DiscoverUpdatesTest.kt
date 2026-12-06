package app.mybooks

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import app.mybooks.ui.DiscoverSearchTopBar
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import app.mybooks.sources.BrowseTopic
import app.mybooks.sources.BrowseTopicsBatch
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.CatalogSearchBatch
import app.mybooks.sources.SourceInfo
import app.mybooks.ui.AppTheme
import app.mybooks.ui.DiscoverScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertTrue
import app.mybooks.ui.ExploreSearchSession
import android.os.SystemClock
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class DiscoverUpdatesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val source = SourceInfo("audible", "Audible", "", true)
    private fun book(index: Int) = CatalogBook("audible", "fixture-$index", "Journey $index", "Writer $index", durationMs = 3_600_000)
    private fun capture(name: String) {
        File(app.cacheDir, name).outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
    private fun waitFor(text: String) = compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test fun incomingResultsKeepTheVisibleBookAnchoredAndNewRowsRemainReachable() {
        val initial = (0 until 800).map(::book)
        val complete = CompletableDeferred<Unit>()
        compose.setContent {
            AppTheme(ThemeMode.LIGHT) {
                DiscoverScreen(app, listOf(source), emptyList(), emptyList(), onSave = {}, onFollow = {}, onDownload = {},
                    loadTopics = { BrowseTopicsBatch(listOf(BrowseTopic("audible", "fantasy", "Fantasy")), emptyMap()) }, loadExploreMetadata = { emptyList() },
                    loadTopicCatalog = { _, _, update ->
                        update(CatalogSearchBatch(initial, emptyMap(), 1))
                        complete.await()
                        CatalogSearchBatch((0 until 1000).map { book(it).let { b -> if (it == 400) b.copy(durationMs = 7_200_000) else b } }, emptyMap(), 0)
                    })
            }
        }
        waitFor("Journey 0")
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(403)
        compose.onNodeWithText("Journey 400").assertIsDisplayed()
        complete.complete(Unit)
        waitFor("2 h")
        compose.onNodeWithText("Journey 400").assertIsDisplayed()
        list.performScrollToIndex(1002)
        compose.onNodeWithText("Journey 999").assertIsDisplayed().performClick()
        compose.onNodeWithText("Sources").assertExists()
    }

    @Test fun sourceSwitchCancelsPreviousResultsAndShowsTheSelectedSource() {
        val cancelled = AtomicBoolean(false)
        val second = SourceInfo("org.archive.librivox", "LibriVox", "", false)
        compose.setContent {
            AppTheme(ThemeMode.LIGHT) {
                DiscoverScreen(app, listOf(source, second), emptyList(), emptyList(), onSave = {}, onFollow = {}, onDownload = {},
                    loadTopics = { BrowseTopicsBatch(listOf(BrowseTopic("audible", "fantasy", "Fantasy")), emptyMap()) }, loadExploreMetadata = { emptyList() },
                    loadTopicCatalog = { _, selected, update ->
                        if (selected == null) {
                            try {
                                update(CatalogSearchBatch(listOf(book(1)), emptyMap(), 1))
                                awaitCancellation()
                            } finally { cancelled.set(true) }
                        } else CatalogSearchBatch(listOf(book(2)), emptyMap(), 0)
                    })
            }
        }
        waitFor("Journey 1")
        compose.onNode(hasClickAction() and hasText("Audible") and isSelectable()).performClick()
        waitFor("Journey 2")
        assertTrue(cancelled.get())
        compose.onNodeWithText("Journey 1").assertDoesNotExist()
    }

    @Test fun clearSearchCancelsPendingResultsAndReturnsToBrowse() {
        val cancelled = AtomicBoolean(false)
        val session = ExploreSearchSession()
        compose.setContent {
            AppTheme(ThemeMode.LIGHT) { Column(Modifier.fillMaxSize()) {
                if (session.activeQuery.isNotBlank()) DiscoverSearchTopBar(session)
                DiscoverScreen(app, listOf(source), emptyList(), emptyList(), onSave = {}, onFollow = {}, onDownload = {},
                    requestedSearch = "old query", searchSession = session, loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(listOf(book(2)), emptyMap(), 0) }, loadTopics = { BrowseTopicsBatch(listOf(BrowseTopic("audible", "fantasy", "Fantasy")), emptyMap()) }, loadExploreMetadata = { emptyList() },
                    loadCatalog = { _, _, browse, update ->
                        if (!browse) {
                            try {
                                update(CatalogSearchBatch(listOf(book(1)), emptyMap(), 1))
                                awaitCancellation()
                            } finally { cancelled.set(true) }
                        } else CatalogSearchBatch(listOf(book(2)), emptyMap(), 0)
                    })
            } }
        }
        waitFor("Journey 1")
        capture("explore-clear-before.png")
        compose.onNodeWithContentDescription("Clear search").performClick()
        waitFor("Journey 2")
        assertTrue(cancelled.get())
        compose.onNode(hasSetTextAction()).assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        compose.onNodeWithContentDescription("Clear search").assertDoesNotExist()
        compose.onNodeWithText("Journey 1").assertDoesNotExist()
        capture("explore-clear-after.png")
    }

    @Test fun quickOverlayKeepsSearchAndLongAbsenceClearsItOnReturn() {
        val session = ExploreSearchSession()
        val active = mutableStateOf(true)
        compose.setContent {
            AppTheme(ThemeMode.LIGHT) { Column(Modifier.fillMaxSize()) {
                if (session.activeQuery.isNotBlank()) DiscoverSearchTopBar(session)
                DiscoverScreen(app, listOf(source), emptyList(), emptyList(), onSave = {}, onFollow = {}, onDownload = {},
                    requestedSearch = "old query", searchSession = session, active = active.value,
                    loadTopics = { BrowseTopicsBatch(listOf(BrowseTopic("audible", "fantasy", "Fantasy")), emptyMap()) }, loadExploreMetadata = { emptyList() },
                    loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(listOf(book(0)), emptyMap(), 0) },
                    loadCatalog = { _, _, _, _ -> CatalogSearchBatch(listOf(book(0)), emptyMap(), 0) })
            } }
        }
        compose.waitUntil(15_000) { session.activeQuery == "old query" }
        compose.runOnIdle { active.value = false }
        compose.runOnIdle { active.value = true }
        compose.runOnIdle { org.junit.Assert.assertEquals("old query", session.activeQuery) }
        compose.runOnIdle { active.value = false }
        compose.runOnIdle {
            session.awaySinceMs = SystemClock.elapsedRealtime() - ExploreSearchSession.INACTIVITY_MS
            active.value = true
        }
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Clear search").fetchSemanticsNodes().isEmpty() }
        compose.onNode(hasSetTextAction()).assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        compose.onNodeWithText("Results for “old query”").assertDoesNotExist()
    }

    @Test fun systemBackAndReselectRequestReturnToEarlierExplore() {
        val session = ExploreSearchSession()
        compose.setContent { AppTheme(ThemeMode.LIGHT) { androidx.compose.foundation.layout.Column {
            if (session.activeQuery.isNotBlank()) DiscoverSearchTopBar(session)
            DiscoverScreen(app, listOf(source), emptyList(), emptyList(), {}, {}, {}, searchSession = session,
                loadTopics = { BrowseTopicsBatch(listOf(BrowseTopic("audible", "fantasy", "Fantasy")), emptyMap()) }, loadExploreMetadata = { emptyList() },
                loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(listOf(book(2)), emptyMap(), 0) },
                loadCatalog = { _, _, _, _ -> CatalogSearchBatch(listOf(book(1)), emptyMap(), 0) })
        } } }
        waitFor("Journey 2")
        repeat(2) { attempt ->
            compose.onNode(hasSetTextAction()).performTextInput("Journey")
            compose.onNode(hasSetTextAction()).performImeAction()
            waitFor("Journey 1")
            if (attempt == 0) compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            else compose.runOnIdle { session.clear() } // The production reselect calls this same session action.
            waitFor("Journey 2")
            compose.onNode(hasSetTextAction()).assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
            compose.onNodeWithText("Results for “Journey”").assertDoesNotExist()
        }
    }

    @Test fun libraryUpdatesRefreshOnDeviceWithoutReplacingTheCatalog() {
        val saved = mutableStateOf(emptyList<Book>())
        compose.setContent {
            AppTheme(ThemeMode.LIGHT) {
                DiscoverScreen(app, listOf(source), saved.value, emptyList(), onSave = {}, onFollow = {}, onDownload = {},
                    loadTopics = { BrowseTopicsBatch(listOf(BrowseTopic("audible", "fantasy", "Fantasy")), emptyMap()) }, loadExploreMetadata = { emptyList() },
                    loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(listOf(book(0)), emptyMap(), 0) },
                    loadCatalog = { _, _, _, _ -> CatalogSearchBatch(listOf(book(0)), emptyMap(), 0) })
            }
        }
        waitFor("Journey 0")
        compose.onNodeWithText("On device  ·  Audible").assertDoesNotExist()
        compose.runOnIdle {
            saved.value = listOf(Book(title = "Journey 0 (Unabridged)", author = "Writer 0",
                tracks = listOf(AudioTrack("file:///fixture.m4b", "fixture.m4b"))))
        }
        waitFor("On device  ·  Audible")
        File(app.cacheDir, "discover-on-device.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.runOnIdle { saved.value = emptyList() }
        compose.waitUntil(15_000) { compose.onAllNodesWithText("On device  ·  Audible").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Journey 0").assertIsDisplayed()
    }
}
