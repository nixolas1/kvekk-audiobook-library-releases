@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.mybooks

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.sources.*
import app.mybooks.ui.*
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File
import java.time.LocalDate
import androidx.test.platform.app.InstrumentationRegistry

/** Actual Following navigation with explicitly labelled offline recording evidence. */
class FollowingShelvesJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val follows = mutableStateOf(listOf(Follow("author", "Zara Sample"), Follow("author", "Ada Sample"), Follow("series", "Sample Saga"), Follow("narrator", "Sample Narrator")))
    private var originalSort: String? = null
    private var originalReleaseState: String? = null
    private var releasesInitialized = false
    @After fun restore() {
        if (app.packageName != "app.mybooks.dialqa") return
        app.getSharedPreferences("discovery-following", 0).edit().apply { originalSort?.let { putString("sort", it) } ?: remove("sort") }.commit()
        if (releasesInitialized) app.getSharedPreferences("release-agenda-v1", 0).edit().clear().apply { originalReleaseState?.let { putString("state", it) } }.commit()
    }
    private fun await(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun vertical() = compose.onNode(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
    private fun reveal(text: String) { vertical().performScrollToNode(hasText(text)) }
    @Test fun authorShelvesDateOrderGlobalSortAndDetailUnfollowKeepOtherKinds() {
        assumeTrue(app.packageName == "app.mybooks.dialqa")
        val prefs = app.getSharedPreferences("discovery-following", 0)
        originalSort = prefs.getString("sort", null); prefs.edit().putString("sort", "Recent").commit()
        val art = File(app.cacheDir, "following-sample-wave.jpg")
        InstrumentationRegistry.getInstrumentation().context.assets.open("release-fixtures/wave.jpg").use { input -> art.outputStream().use(input::copyTo) }
        val today = LocalDate.now()
        fun book(id: String, title: String, author: String, date: LocalDate?) = CatalogBook("audible", id, title, author,
            coverUrl = art.toURI().toString(), releaseDate = date?.toString(), narrator = "Sample Narrator", sourceUrl = "https://www.audible.com/pd/$id")
        val rows = listOf(book("z-new", "Sample · Zara newest", "Zara Sample", today.minusDays(1)), book("z-old", "Sample · Zara older", "Zara Sample", today.minusDays(10)),
            book("z-scheduled", "Sample · Zara upcoming", "Zara Sample", today.plusDays(12)),
            book("z-unknown", "Sample · Zara undated", "Zara Sample", null), book("a-new", "Sample · Ada newest", "Ada Sample", today.minusDays(2)))
        val releasePrefs = app.getSharedPreferences("release-agenda-v1", 0)
        originalReleaseState = releasePrefs.getString("state", null); releasesInitialized = true
        releasePrefs.edit().clear().commit()
        ReleaseRepository(app).also { repository ->
            repository.observe(rows, emptyList(), follows.value, "us")
            repository.acknowledgeReveal(repository.state.value.entries.map { it.key })
        }
        compose.setContent { AppTheme(ThemeMode.LIGHT) {
            CompositionLocalProvider(LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(emptyList(), emptyMap(), 0) }) {
                Scaffold(topBar = { TopAppBar(title = { Text("Discover") }) }, bottomBar = {
                    NavigationBar { listOf("Library", "Discover", "Profile").forEach { NavigationBarItem(it == "Discover", {}, icon = { Text(it) }) } }
                }) { padding -> Column(Modifier.padding(padding)) {
                    Text("Sample followed recordings · offline fixture", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.labelSmall)
                    DiscoveryHome(app, listOf(SourceInfo("audible", "Audible", "", true)), emptyList(), follows.value,
                        onSave = {}, onFollow = {}, onFollowSeries = {}, onUnfollow = { removed -> follows.value = follows.value.filterNot { it == removed } },
                        onDownload = {}, onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {}, loadCached = { emptyMap() },
                        load = { target, _, _ -> DiscoveryResult(rows.filter { matchesDiscoveryTarget(it, target) }, System.currentTimeMillis()) },
                        loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) })
                } }
            }
        } }
        compose.onNodeWithText("Following").performClick()
        DesignCapture.awaitDisplayed(compose, hasText("Authors you follow"))
        await("Sample · Zara newest")
        DesignCapture.capture(compose, "following-author-recordings", hasText("Sample · Zara newest"), "sample followed authors, newest recordings first", ThemeMode.LIGHT, "following-shelves")
        assertTrue("Newest left=${compose.onNodeWithText("Sample · Zara newest").fetchSemanticsNode().boundsInRoot.left}, older left=${compose.onNodeWithText("Sample · Zara older").fetchSemanticsNode().boundsInRoot.left}", compose.onNodeWithText("Sample · Zara newest").fetchSemanticsNode().boundsInRoot.left < compose.onNodeWithText("Sample · Zara older").fetchSemanticsNode().boundsInRoot.left)
        compose.onAllNodesWithContentDescription("Unfollow Zara Sample").assertCountEquals(0)
        compose.onNodeWithText("Recent releases").performClick()
        compose.onNodeWithText("Alphabetical").performClick()
        compose.waitUntil(5_000) { prefs.getString("sort", null) == "Alphabetical" }
        vertical().performScrollToIndex(0)
        compose.onNodeWithText("Ada Sample").assertIsDisplayed()
        compose.onNodeWithText("Ada Sample").performClick()
        reveal("Unfollow author")
        compose.onNodeWithText("Unfollow author").performClick()
        compose.waitUntil(5_000) { follows.value.none { it.kind == "author" && it.name == "Ada Sample" } }
        compose.onNodeWithContentDescription("Back to discovery").performClick()
        reveal("Series and narrators")
        compose.onNodeWithText("Sample Saga").assertExists()
        compose.onNodeWithText("Sample Narrator").assertExists()
        compose.runOnIdle { follows.value = follows.value + Follow("author", "Empty Sample") }
        reveal("Empty Sample")
        reveal("No matching books returned by your sources.")
        compose.onNodeWithText("Empty Sample").assertExists()
        DesignCapture.capture(compose, "following-empty-and-other-kinds", hasText("No matching books returned by your sources."), "empty author retained alongside series and narrator follows", ThemeMode.LIGHT, "following-shelves")
    }
}
