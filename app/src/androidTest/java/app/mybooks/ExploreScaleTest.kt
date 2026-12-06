package app.mybooks

import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.Book
import app.mybooks.data.Follow
import app.mybooks.data.PickBooksFeed
import app.mybooks.data.PickFeedBatch
import app.mybooks.data.PickFeedProvider
import app.mybooks.data.ThemeMode
import app.mybooks.sources.*
import app.mybooks.ui.AppTheme
import app.mybooks.ui.ExploreDialScreen
import app.mybooks.ui.ExploreDialUiState
import app.mybooks.ui.PickBooksScreen
import app.mybooks.ui.PickBooksSession
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Real Explore composables with offline fixtures; never rate, save, or modify library data.
 * Like DiscoverScrollTest, CPU deltas include UI work between idle boundaries, not total process CPU.
 * Placeholder/empty-state observations are semantics samples, not proof of every rendered frame.
 */
@RunWith(AndroidJUnit4::class)
class ExploreScaleTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun recommendationsPage() = profile("recommendationsPage") { app, data, report, frames ->
        // The production default is six. Expand only in-memory UI state for twenty new viewports.
        val state = ExploreDialUiState().apply { distance = ExploreDistance.Close; limit = 200 }
        val start = SystemClock.elapsedRealtimeNanos()
        renderDial(app, data, state, detailed = true)
        awaitPick(data.candidates, start, report, observePlaceholder = true)
        val count = compose.runOnIdle { state.recommendationScroll.layoutInfo.totalItemsCount }
        report.put("listItems", count).put("recommendationLimit", state.limit)
        // Two header items precede recommendations; reserve the final footer items.
        assertTrue("Expected enough recommendations for twenty scroll steps", count >= 25)
        val list = compose.onNode(hasScrollToIndexAction())
        repeat(20) { step ->
            val index = 2 + (step + 1) * (count - 5) / 20
            measureStep(report, frames, "scroll-$step") { list.performScrollToIndex(index) }
                .put("index", index)
        }
        assertNoEmptyMessage()
    }

    @Test fun exploreDial() = profile("exploreDial") { app, data, report, frames ->
        val state = ExploreDialUiState().apply { distance = ExploreDistance.Close }
        val start = SystemClock.elapsedRealtimeNanos()
        renderDial(app, data, state, detailed = false)
        awaitPick(data.candidates, start, report)
        val transitions = JSONArray()
        report.put("distanceChanges", transitions)
        listOf("A step out", "Far afield").forEach { label ->
            // Bring controls back into view without including that scroll in click latency.
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
            compose.onNodeWithText(label).assertIsDisplayed()
            measureStep(report, frames, label) {
                val clickedAt = SystemClock.elapsedRealtimeNanos()
                compose.onNodeWithText(label).performClick()
                val transition = JSONObject().put("distance", label)
                transitions.put(transition)
                awaitPick(data.candidates, clickedAt, transition)
                compose.onNode(hasText(label) and isSelected()).assertExists()
            }
        }
        assertNoEmptyMessage()
    }

    @Test fun rateFinishedBooks() = profile("rateFinishedBooks") { app, data, report, frames ->
        val session = PickBooksSession().apply {
            // Screen loaders below do not supply the picker feed. Inject its provider separately.
            feed = PickBooksFeed(PickFeedProvider { _, _, _ -> PickFeedBatch(data.candidates) })
            // The live library flow can replace the composable's initial saved argument.
            libraryCandidates = data.saved.map { it.discoveryBook() }
            communityChecked = true
        }
        val start = SystemClock.elapsedRealtimeNanos()
        compose.setContent {
            AppTheme(ThemeMode.LIGHT) {
                PickBooksScreen(app, data.sources, data.saved, data.candidates, data.taste, session,
                    onOpen = {}, onBack = {}, follows = data.follows, onSave = {}, onBrowse = {},
                    loadTopics = { BrowseTopicsBatch(data.taxonomy, emptyMap()) },
                    loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(data.candidates, emptyMap(), 0) },
                    loadCatalog = { _, _, _, _ -> CatalogSearchBatch(data.candidates, emptyMap(), 0) })
            }
        }
        awaitPick(session.libraryCandidates.orEmpty(), start, report)
        val grid = compose.onNode(hasScrollToIndexAction())
        repeat(20) { step ->
            val index = 12 + step * 18
            measureStep(report, frames, "scroll-$step") { grid.performScrollToIndex(index) }
                .put("index", index)
        }
    }

    private fun renderDial(app: AudiobookApp, data: Fixture, state: ExploreDialUiState, detailed: Boolean) {
        compose.setContent {
            AppTheme(ThemeMode.LIGHT) {
                ExploreDialScreen(app, data.sources, data.saved, data.follows, data.taste,
                    data.candidates, loading = false, uiState = state,
                    loadTopics = { BrowseTopicsBatch(data.taxonomy, emptyMap()) },
                    loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(data.candidates, emptyMap(), 0) },
                    loadCatalog = { _, _, _, _ -> CatalogSearchBatch(data.candidates, emptyMap(), 0) },
                    onRate = {}, onBrowse = {}, onOpen = {}, detailed = detailed, onSave = {})
            }
        }
    }

    private fun assertNoEmptyMessage() {
        assertTrue("Empty recommendations message flashed before results",
            compose.onAllNodes(hasText("No supported recommendations here yet", substring = true))
                .fetchSemanticsNodes().isEmpty())
    }

    private fun awaitPick(books: List<CatalogBook>, start: Long, report: JSONObject,
                          observePlaceholder: Boolean = false) {
        val titles = books.map { it.title }.toSet()
        val titleMatcher = SemanticsMatcher("fixture book title") { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text in titles } == true
        }
        report.put("placeholderSeenBeforeResults", false).put("placeholderMs", JSONObject.NULL)
            .put("emptySeenBeforeResults", false)
        compose.waitUntil(15_000) {
            // Check the failure state on every poll, including the poll that first sees a title.
            val empty = compose.onAllNodes(hasText("No supported recommendations here yet", substring = true))
                .fetchSemanticsNodes().isNotEmpty()
            if (empty) report.put("emptySeenBeforeResults", true)
            assertTrue("Empty recommendations message flashed before results", !empty)
            if (observePlaceholder && !report.getBoolean("placeholderSeenBeforeResults") &&
                compose.onAllNodesWithContentDescription("Loading recommendations").fetchSemanticsNodes().isNotEmpty()) {
                report.put("placeholderSeenBeforeResults", true).put("placeholderMs", elapsedMs(start))
            }
            val matches = compose.onAllNodes(titleMatcher)
            val nodes = matches.fetchSemanticsNodes()
            val displayed = nodes.indices.firstOrNull { matches[it].isDisplayed() }
            if (displayed != null) {
                val time = elapsedMs(start)
                report.put("firstPickMs", time).put("firstPickTitle",
                    nodes[displayed].config[SemanticsProperties.Text].first { it.text in titles }.text)
                assertTrue("First pick exceeded 15 seconds: $time ms", time <= 15_000)
                true
            } else false
        }
    }

    private fun measureStep(report: JSONObject, frames: CopyOnWriteArrayList<Long>, label: String,
                            action: () -> Unit): JSONObject {
        val step = JSONObject().put("label", label).put("frameStart", frames.size)
        report.getJSONArray("steps").put(step)
        val cpuStart = compose.runOnIdle { Debug.threadCpuTimeNanos() }
        val start = SystemClock.elapsedRealtimeNanos()
        action()
        compose.waitForIdle()
        val cpuMs = (compose.runOnIdle { Debug.threadCpuTimeNanos() } - cpuStart) / 1_000_000.0
        step.put("cpuMs", cpuMs).put("elapsedMs", elapsedMs(start)).put("frameEnd", frames.size)
        report.getJSONArray("viewportCpuMs").put(cpuMs)
        return step
    }

    private fun elapsedMs(start: Long) = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0

    private fun profile(case: String,
                        test: (AudiobookApp, Fixture, JSONObject, CopyOnWriteArrayList<Long>) -> Unit) {
        val app = compose.activity.application as AudiobookApp
        val data = fixture()
        val frames = CopyOnWriteArrayList<Long>()
        val handler = HandlerThread("explore-scale-frame-metrics").apply { start() }
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            frames += metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        }
        val report = JSONObject().put("case", case).put("savedBooks", data.saved.size)
            .put("tasteRatings", data.taste.size).put("follows", data.follows.size)
            .put("catalogBooks", data.candidates.size).put("steps", JSONArray())
            .put("viewportCpuMs", JSONArray()).put("status", "running")
        var attached = false
        var tracing = false
        try {
            compose.runOnUiThread {
                compose.activity.window.addOnFrameMetricsAvailableListener(listener, Handler(handler.looper))
                attached = true
            }
            if (InstrumentationRegistry.getArguments().getString("traceExplore") == "true") {
                val trace = File(app.cacheDir, "explore-$case.trace")
                Debug.startMethodTracingSampling(trace.path, 32 * 1024 * 1024, 1000)
                tracing = true
                report.put("methodTrace", trace.name)
            }
            test(app, data, report, frames)
            report.put("status", "passed")
        } catch (failure: Throwable) {
            report.put("status", "failed").put("failure", failure.toString())
            throw failure
        } finally {
            try {
                try {
                    if (tracing) Debug.stopMethodTracing()
                } finally {
                    if (attached) compose.runOnUiThread { compose.activity.window.removeOnFrameMetricsAvailableListener(listener) }
                }
            } finally {
                handler.quitSafely()
                handler.join()
                val label = InstrumentationRegistry.getArguments().getString("profileLabel", "current")
                    .replace(Regex("[^a-zA-Z0-9_-]"), "")
                report.put("profileLabel", label).put("frameMs", JSONArray(frames.map { it / 1_000_000.0 }))
                val file = File(app.cacheDir, "explore-scale-$label-$case.json")
                file.writeText(report.toString())
                Log.i("ExploreScale", "$case ${report.getString("status")}: firstPickMs=${report.opt("firstPickMs")}, steps=${report.getJSONArray("steps").length()}, frames=${frames.size}, report=${file.name}")
            }
        }
    }

    private data class Fixture(val saved: List<Book>, val taste: List<Taste>, val follows: List<Follow>,
        val candidates: List<CatalogBook>, val taxonomy: List<BrowseTopic>) {
        val sources = (0 until 5).map { SourceInfo("source-$it", "Fixture $it", "", true) }
    }

    // Copied from the JVM sources.ExploreScaleTest: androidTest cannot depend on test sources.
    private fun fixture(savedCount: Int = 500, tasteCount: Int = 300, followCount: Int = 100,
                        candidateCount: Int = 3000): Fixture {
        val tags = listOf("Fantasy", "History", "Science fiction", "Mystery", "Romance", "Witty", "Mythology", "Satire")
        val descriptions = listOf("witty space galaxy robot", "satirical historical empire century",
            "mythology magic dragon kingdom", "lyrical detective murder investigation", "historical empire century",
            "funny romance marriage", "poetic storytelling space planet", "absurd folklore voice legend")
        fun catalog(index: Int, prefix: String, authors: Int) = CatalogBook(
            "source-${index % 5}", "$prefix-$index", "$prefix Book $index", "Writer ${index % authors}",
            description = descriptions[index % descriptions.size],
            series = "Series ${index % 120} #${index % 9 + 1}",
            tags = listOf(tags[index % tags.size], tags[(index + 1) % tags.size], "Shared", "shared"),
            language = listOf("en", "no", "de", "es", "fr")[index % 5],
            goodreadsRating = 4.0 + (index % 10) * .1, goodreadsRatingCount = 4000 + index,
        )
        val saved = (0 until savedCount).map { index ->
            val book = catalog(index, "Saved", 20)
            Book(id = "saved-$index", title = book.title, author = book.author,
                description = book.description + " " + book.tags.joinToString(" "),
                sourceId = book.sourceId, sourceBookId = book.id, series = book.series,
                finished = index % 2 == 0, lastPlayedAt = index.toLong(), addedAt = 0)
        }
        val taste = (0 until tasteCount).map { index -> Taste(catalog(index, "Rated", 20),
            when (index % 10) { 0 -> "disliked"; 1 -> "hidden"; else -> "liked" }) }
        val follows = (0 until followCount).map { index ->
            if (index < 40) Follow("author", "Writer $index") else Follow("series", "Series ${index - 40}")
        }
        val candidates = (0 until candidateCount).map { catalog(it, "Catalog", 40) }
        val taxonomy = (0 until 5).flatMap { source -> tags.mapIndexed { index, tag ->
            BrowseTopic("source-$source", "$source-$index", tag, 100 + index, if (index % 2 == 0) "tag" else "category")
        } }
        return Fixture(saved, taste, follows, candidates, taxonomy)
    }
}
