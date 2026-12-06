package app.mybooks

import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Same real Discover list, deterministic data, no provider traffic or library mutations.
 * Reports UI-thread CPU per new viewport and frame durations, not a device-independent FPS claim.
 */
@RunWith(AndroidJUnit4::class)
class DiscoverScrollTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun longCatalogWithEmptyLibrary() = scrollCatalog(0)
    @Test fun longCatalogWithLargeLibrary() = scrollCatalog(1000)

    private fun scrollCatalog(librarySize: Int) {
        val app = compose.activity.application as AudiobookApp
        val books = (0 until 2000).map { index ->
            CatalogBook("audible", "fixture-$index", "Fantasy journey ${index.toString().padStart(4, '0')}",
                "Writer $index", series = "Chronicles #$index", durationMs = 3_600_000, sizeBytes = 100_000_000)
        }
        val saved = (0 until librarySize).map { index ->
            Book(id = "saved-$index", title = "Existing library book $index", author = "Saved Writer $index",
                tracks = listOf(AudioTrack("file:///fixture-$index.m4b", "$index.m4b")))
        }
        compose.setContent {
            AppTheme(ThemeMode.LIGHT) {
                DiscoverScreen(app, listOf(SourceInfo("audible", "Audible", "", true)), saved, emptyList(),
                    onSave = {}, onFollow = {}, onDownload = {},
                    loadTopics = { BrowseTopicsBatch(listOf(BrowseTopic("audible", "fantasy", "Fantasy")), emptyMap()) }, loadExploreMetadata = { emptyList() },
                    loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(books, emptyMap(), 0) })
            }
        }
        compose.waitUntil(30_000) { compose.onAllNodesWithText(books[0].title).fetchSemanticsNodes().isNotEmpty() }
        val list = compose.onNode(hasScrollToIndexAction())
        // Warm the renderer; every measured jump brings unseen books into view.
        repeat(3) { list.performScrollToIndex(10 + it * 8); compose.waitForIdle() }
        val frames = CopyOnWriteArrayList<Long>()
        val handler = HandlerThread("discover-frame-metrics").apply { start() }
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ -> frames += metrics.getMetric(FrameMetrics.TOTAL_DURATION) }
        compose.runOnIdle { compose.activity.window.addOnFrameMetricsAvailableListener(listener, Handler(handler.looper)) }
        val cpu = mutableListOf<Long>()
        var tracing = InstrumentationRegistry.getArguments().getString("traceDiscovery") == "true"
        if (tracing) Debug.startMethodTracingSampling(File(app.cacheDir, "discover-scroll-$librarySize.trace").path, 16 * 1024 * 1024, 1000)
        try {
            repeat(24) { step ->
                val start = compose.runOnIdle { Debug.threadCpuTimeNanos() }
                list.performScrollToIndex(50 + step * 8)
                compose.waitForIdle()
                cpu += compose.runOnIdle { Debug.threadCpuTimeNanos() } - start
            }
            if (tracing) { Debug.stopMethodTracing(); tracing = false }
            // A deep row is still reachable and opens its own source comparison.
            list.performScrollToIndex(1903)
            compose.onNodeWithText(books[1900].title).assertIsDisplayed().performClick()
            compose.onNodeWithText("Sources").assertExists()
            assertTrue(compose.onAllNodes(hasText("Fantasy journey", substring = true)).fetchSemanticsNodes().size < 30)
        } finally {
            if (tracing) Debug.stopMethodTracing()
            compose.runOnIdle { compose.activity.window.removeOnFrameMetricsAvailableListener(listener) }
            handler.quitSafely(); handler.join()
            val label = InstrumentationRegistry.getArguments().getString("profileLabel", "current").replace(Regex("[^a-zA-Z0-9_-]"), "")
            val report = JSONObject().put("catalogBooks", books.size).put("savedBooks", saved.size)
                .put("viewportCpuMs", JSONArray(cpu.map { it / 1_000_000.0 }))
                .put("frameMs", JSONArray(frames.map { it / 1_000_000.0 }))
            File(app.cacheDir, "discover-$label-$librarySize.json").writeText(report.toString())
        }
    }
}
