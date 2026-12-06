package app.mybooks

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import app.mybooks.sources.*
import app.mybooks.ui.AppTheme
import app.mybooks.ui.DiscoverScreen
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

class ExploreTopicsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val source = SourceInfo("fixture", "Fixture source", "", false)
    private fun capture(name: String) {
        compose.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.getExternalFilesDir(null), "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    private fun awaitText(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun click(label: String) {
        val node = compose.onNode(hasClickAction() and hasText(label, substring = true))
        if (label !in setOf("Authors", "Series", "Related tags", "Browse more")) node.performScrollTo()
        node.performClick()
    }

    @Test fun personalRelatedAndProviderTopicsUseNativeReferencesWithDynamicEntities() {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val opened = CopyOnWriteArrayList<List<BrowseTopic>>()
        val searches = CopyOnWriteArrayList<String>()
        val topics = listOf(BrowseTopic("fixture", "fantasy-tag", "Fantasy"), BrowseTopic("fixture", "comedy-tag", "Comedy"),
            BrowseTopic("fixture", "subject-17", "Philosophy", 120, "subject"))
        val metadata = listOf(CatalogBook("fixture", "night", "Night Watch", "Terry Pratchett", series = "Discworld", tags = listOf("Fantasy")),
            CatalogBook("fixture", "related", "Other Worlds", "Related Writer", series = "Related Sequence", tags = listOf("Fantasy", "Comedy")))
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            DiscoverScreen(app, listOf(source), listOf(Book(title = "Night Watch", author = "Terry Pratchett", series = "Discworld")), emptyList(), {}, {}, {},
                loadTopics = { BrowseTopicsBatch(topics, emptyMap()) }, loadExploreMetadata = { metadata },
                loadTopicCatalog = { refs, _, _ -> opened += refs; CatalogSearchBatch(emptyList(), emptyMap(), 0) },
                loadCatalog = { term, _, _, _ -> searches += term; CatalogSearchBatch(emptyList(), emptyMap(), 0) })
        } } }
        awaitText("From your library and follows")
        capture("explore-personal-topics")
        click("Related tags")
        click("Comedy")
        awaitText("Related to your tags")
        compose.waitUntil(5_000) { opened.any { refs -> refs.any { it.id == "comedy-tag" } } }
        click("Browse more")
        click("Philosophy")
        awaitText("Popular library subjects")
        compose.waitUntil(5_000) { opened.any { refs -> refs.any { it.id == "subject-17" && it.kind == "subject" } } }
        assertTrue("Topic chips must not become text searches", searches.isEmpty())
        capture("explore-provider-topic")
        click("Authors")
        compose.onNode(hasClickAction() and hasText("Terry Pratchett")).assertIsDisplayed()
        capture("explore-dynamic-authors")
        click("Series")
        compose.onNode(hasClickAction() and hasText("Discworld")).assertIsDisplayed()
        capture("explore-dynamic-series")
    }

    @Test fun emptyLibraryOffersProviderTopicsAndExplainsMissingEntities() {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        compose.setContent { AppTheme(ThemeMode.DARK) { Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            DiscoverScreen(app, listOf(source), emptyList(), emptyList(), {}, {}, {},
                loadTopics = { BrowseTopicsBatch(listOf(BrowseTopic("fixture", "subject-1", "History", 500, "subject")), emptyMap()) },
                loadExploreMetadata = { emptyList() }, loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) },
                loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) })
        } } }
        awaitText("History")
        capture("explore-empty-library-topics")
        click("Authors")
        compose.onNodeWithText("Save a book or follow an author to find authors here.").assertIsDisplayed()
        click("Series")
        compose.onNodeWithText("Save a series book or follow a series to find it here.").assertIsDisplayed()
        compose.onNodeWithText("History", substring = false).assertDoesNotExist()
        compose.onNodeWithText("No results. Choose another topic, author or series, or search.").assertDoesNotExist()
        capture("explore-empty-series")
    }
}
