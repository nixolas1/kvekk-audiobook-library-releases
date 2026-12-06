package app.mybooks.sources.downpour

import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Explicit public catalog check only. Never signs in, buys, previews or downloads audio. */
class DownpourPublicCatalogTest {
    @Test fun registeredSourceFindsAutomaticNoodleFromItsPublicCatalog() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        assumeTrue(InstrumentationRegistry.getArguments().getString("livePublicCatalog") == "true")
        val books = app.sources.search("Automatic Noodle", DownpourSource.ID)
        assertTrue("Exact public edition must appear", books.any { it.id == "book-jsm3" && it.title == "Automatic Noodle" })
        assertTrue(books.all { it.sourceId == DownpourSource.ID && it.audioUrl == null })
        val rows = JSONArray()
        books.forEach { book -> rows.put(JSONObject().put("id", book.id).put("title", book.title)
            .put("author", book.author).put("narrator", book.narrator ?: JSONObject.NULL)
            .put("sourceUrl", book.sourceUrl ?: JSONObject.NULL).put("durationMs", book.durationMs)
            .put("price", book.priceLabel ?: JSONObject.NULL)) }
        File(app.getExternalFilesDir(null), "downpour-public-catalog.json").writeText(rows.toString(2))
    }
}
