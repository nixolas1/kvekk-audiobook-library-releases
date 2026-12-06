package app.mybooks

import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.*
import app.mybooks.sources.CatalogBook
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Test

/** Bounded anonymous diagnostic; upstream availability is recorded, not assumed. */
class PickBooksNetworkSmokeTest {
    @Test fun installedCatalogsOneRealSeed() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AudiobookApp
        check(app.packageName == "app.mybooks.redesignqa")
        val original = app.sources.discoverySelection.value
        val installed = app.sources.sources.value.map { it.id }.toSet()
        val selected = installed.intersect(setOf("goodreads", "org.openlibrary.metadata"))
        val report = JSONObject().put("sampleData", false).put("anonymous", true).put("installed", installed.joinToString(",")).put("selected", selected.joinToString(","))
        try {
            app.sources.selectDiscoverySources(selected)
            val provider = CatalogPickFeedProvider(app.sources, File(app.cacheDir, "qa-network-pick-feed"))
            val seed = CatalogBook("goodreads", "5907", "The Hobbit", "J.R.R. Tolkien", sourceUrl = "https://www.goodreads.com/book/show/5907.The_Hobbit")
            for (request in listOf(PickFeedRequest("related", "qa-real-related", seed = seed), PickFeedRequest("search", "qa-real-search", query = "The Hobbit"))) {
                val started = android.os.SystemClock.elapsedRealtime()
                val batch = provider.load(request, app.sources.discoveryScope(), true)
                report.put(request.kind, JSONObject().put("count", batch.books.size).put("sources", batch.books.map { it.sourceId }.distinct().joinToString(","))
                    .put("warning", batch.warning ?: JSONObject.NULL).put("retryable", batch.retryable).put("elapsedMs", android.os.SystemClock.elapsedRealtime() - started))
            }
        } finally {
            app.sources.selectDiscoverySources(original ?: installed)
            File(app.getExternalFilesDir(null), "pick-books-network-smoke.json").writeText(report.toString(2))
        }
    }
}
