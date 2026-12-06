package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.sources.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.After
import org.junit.Rule
import org.junit.Test

class CatalogDetailActionsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var previousSources: Set<String>? = null
    @Before fun offlineSourceSelection() {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        previousSources = app.sources.discoverySelection.value
        app.sources.selectDiscoverySources(emptySet())
    }
    @After fun restoreSourceSelection() {
        val app = compose.activity.application as AudiobookApp
        if (app.packageName != "app.mybooks.redesignqa") return
        app.sources.selectDiscoverySources(previousSources ?: app.sources.sources.value.map { it.id }.toSet())
        if (previousSources == null) app.getSharedPreferences("discovery-sources", 0).edit().remove("enabled").commit()
    }

    @Test fun metadataOnlyAddAndRatingActions() = verifyDetail(false)

    @Test fun ownedDownloadThenAddAndRatingActions() = verifyDetail(true)

    private fun verifyDetail(owned: Boolean) {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val book = CatalogBook(if (owned) "audible.owned" else AudiobookDbSource.ID, "catalog-compact", "The Lantern Keeper", "Morgan Rivers", narrator = "Catalog Narrator")
        var savedBook: CatalogBook? = null
        var rated: String? = null
        var similar: CatalogBook? = null
        compose.setContent {
            val saved = remember { mutableStateListOf<Book>() }
            var taste by remember { mutableStateOf(emptyList<Taste>()) }
            DesignComponent(ThemeMode.DARK) {
                DiscoverDetail(app, groupCatalog(listOf(book)).first(), emptyList(), saved, emptyList(), {},
                    onSave = { savedBook = it; saved += Book(title = it.title, author = it.author) },
                    onFollow = {}, onDownload = {}, onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {},
                    taste = taste, onTaste = { candidate, verdict -> rated = verdict; taste = verdict?.let { listOf(Taste(candidate, it)) }.orEmpty() },
                    onSimilar = { similar = it })
            }
        }
        val prefix = if (owned) "detail-owned" else "detail-metadata"
        fun capture(suffix: String, ready: SemanticsMatcher) = DesignCapture.capture(compose, "$prefix-$suffix", ready,
            "Native catalog-detail fixture; ${if (owned) "owned Audible recording with download group, no account" else "metadata-only, no download group"}; no parent navigation",
            ThemeMode.DARK, "catalog-add-rating-component")
        compose.onNodeWithText("Add to library").assertIsDisplayed().assertIsEnabled()
        compose.onAllNodes(hasText("Add to library") and hasClickAction()).assertCountEquals(1)
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Searching other sources…").fetchSemanticsNodes().isEmpty() }
        compose.onNode(hasText("Sources") and hasClickAction()).performScrollTo()
        capture("add-before-sources", hasText("Add to library"))
        compose.onNodeWithText("Check sizes again").assertDoesNotExist()
        val addBounds = compose.onNodeWithText("Add to library").fetchSemanticsNode().boundsInRoot
        val sourceBounds = compose.onNode(hasText("Sources") and hasClickAction()).fetchSemanticsNode().boundsInRoot
        assertTrue("Add to library precedes Sources: add=$addBounds sources=$sourceBounds", addBounds.bottom <= sourceBounds.top)
        if (owned) {
            compose.onAllNodes(hasText("Download HQ", substring = true) and hasClickAction()).assertCountEquals(1)
            compose.onAllNodes(hasText("Download M4B", substring = true) and hasClickAction()).assertCountEquals(1)
        } else compose.onAllNodes(hasText("Download", substring = true) and hasClickAction()).assertCountEquals(0)
        compose.onNodeWithContentDescription("Like").performScrollTo().assertIsOff()
        compose.onNodeWithContentDescription("Not for me").assertIsOff()
        compose.onNodeWithText("Rate:").assertIsDisplayed()
        val rateBounds = compose.onNodeWithText("Rate:").fetchSemanticsNode().boundsInRoot
        val thumbBounds = compose.onNodeWithContentDescription("Like").fetchSemanticsNode().boundsInRoot
        assertTrue("Rate label precedes inline thumbs", rateBounds.right <= thumbBounds.left)
        assertEquals(rateBounds.center.y, thumbBounds.center.y, 2f)
        capture("thumbs-unselected", hasContentDescription("Like"))
        compose.onNodeWithContentDescription("Like").assertIsOff().performClick()
        compose.onNodeWithContentDescription("Like").assertIsOn()
        compose.runOnIdle { assertEquals("liked", rated) }
        capture("thumbs-liked", hasContentDescription("Like"))
        compose.onNodeWithContentDescription("Not for me").performClick()
        compose.onNodeWithContentDescription("Like").assertIsOff()
        compose.onNodeWithContentDescription("Not for me").assertIsOn()
        compose.runOnIdle { assertEquals("disliked", rated) }
        capture("thumbs-disliked", hasContentDescription("Not for me"))
        compose.onNodeWithContentDescription("Not for me").performClick()
        compose.onNodeWithContentDescription("Not for me").assertIsOff()
        compose.runOnIdle { assertNull(rated) }
        compose.onNodeWithText("Add to library").assertIsDisplayed().performClick()
        compose.onNodeWithText("Added to library").assertIsDisplayed().assertIsNotEnabled()
        compose.runOnIdle { assertEquals(book.id, savedBook?.id) }
        compose.onNodeWithText("Follow author").assertDoesNotExist()
        compose.onNodeWithText("Follow series").assertDoesNotExist()
        compose.onNodeWithText("View series").assertDoesNotExist()
        compose.onNodeWithText("Next up in series").assertDoesNotExist()
        compose.onNodeWithText("Similar books").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Similar books").performClick()
        compose.runOnIdle { assertEquals(book.title, similar?.title) }
    }
}
