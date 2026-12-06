package app.mybooks.sources

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.downloads.HttpDownloader
import app.mybooks.downloads.HttpFileInput
import app.mybooks.downloads.HttpSetEngine
import app.mybooks.sources.auth.SecretStore
import app.mybooks.sources.plugins.html.HtmlCatalogSource
import app.mybooks.sources.plugins.html.HtmlSourcePackage
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Opt-in public-network probe: -e liveSources true. No accounts, purchases or torrent payloads. */
@RunWith(AndroidJUnit4::class)
class PluginLiveTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    @Before fun optIn() { assumeTrue(InstrumentationRegistry.getArguments().getString("liveSources") == "true") }
    private fun json(name: String) = context.assets.open("plugins/$name.source.json").bufferedReader().use { it.readText() }
    private fun source(name: String) = DeclarativeSource(SourcePackage.parse(json(name)), OkHttpFetcher())
    private fun verifyCover(url: String?) {
        assertNotNull("Cover missing", url)
        OkHttpClient().newCall(Request.Builder().url(url!!).build()).execute().use { r ->
            assertTrue("Cover request failed: ${r.code}", r.isSuccessful)
            val bytes = r.body!!.bytes()
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            assertNotNull("Cover was not an image", bitmap); bitmap?.recycle()
        }
    }
    @Test fun goodreadsPluginReturnsRatingsAndPublicShelfOnAndroid(): Unit = runBlocking {
        val plugin = source("goodreads")
        val book = plugin.search("All Systems Red Martha Wells").first { it.author == "Martha Wells" && it.title == "All Systems Red" }
        assertTrue(book.goodreadsRating!! > 0); assertTrue(book.goodreadsRatingCount!! > 0)
        assertEquals("https://www.goodreads.com/book/show/${book.id}", book.goodreadsUrl)
        assertTrue(book.description.isNotBlank()); assertNull(book.audioUrl)
        val shelf = plugin.publicShelf(InstrumentationRegistry.getArguments().getString("goodreadsProfile") ?: "88517742", "currently-reading") { }
        assertTrue(shelf.message, shelf.complete); assertTrue(shelf.books.isNotEmpty())
        assertTrue(shelf.books.all { it.book.title.isNotBlank() && "currently-reading" in it.shelves })
        // Public test profile stays in memory; no library or profile preference is written.
    }
    @Test fun librarySearchHasRealCoversMetadataAndExactProviderAction(): Unit = runBlocking {
        val libby = source("deichman-libby")
        val loan = libby.search("Martha Wells").first()
        assertTrue(loan.durationMs > 0); assertNotNull(loan.narrator); assertNotNull(loan.availabilityLabel)
        assertNull(loan.audioUrl); verifyCover(loan.coverUrl)
        assertTrue((libby.resolve(loan) as AcquisitionPlan.ExternalAction).url.contains("share.libbyapp.com/title/"))
    }
    @Test fun abbPluginSearchesAndResolvesThroughHtmlRuntime(): Unit = runBlocking {
        val secrets = object : SecretStore {
            override fun read(key: String): String? = null
            override fun write(key: String, value: String) = Unit
            override fun delete(key: String) = Unit
        }
        val abb = HtmlCatalogSource(HtmlSourcePackage.parse(json("audiobookbay")), secrets)
        val found = abb.search("all systems red")
        assertTrue("ABB returned no books", found.isNotEmpty())
        assertTrue(found.first().title.isNotBlank())
        val ready = abb.resolve(found.first()) as AcquisitionPlan.Ready
        assertTrue(ready.items.single() is TransferItem.Torrent)
        assertTrue((ready.items.single() as TransferItem.Torrent).magnetUri!!.startsWith("magnet:?"))
    }
    @Test fun librivoxPluginDownloadsACompleteTwelveTrackBookWithPlayableFiles(): Unit = runBlocking {
        val plugin = source("librivox-archive")
        val book = plugin.search("Jabberwocky").first { it.id == "jabberwockyauthors_1004_librivox" }
        verifyCover(book.coverUrl)
        val ready = plugin.resolve(book) as AcquisitionPlan.Ready
        assertEquals(12, ready.items.size)
        val inputs = ready.items.mapIndexed { i, item ->
            val f = item as TransferItem.HttpFile
            HttpFileInput(f.url, f.displayName.orEmpty(), f.expectedBytes, f.sha256, sequence = i)
        }
        val dir = File(context.cacheDir, "live-plugin-chapters").apply { mkdirs() }
        try {
            val staged = HttpSetEngine(HttpDownloader()).download(inputs, dir, {}, { _, _ -> })
            assertEquals(12, staged.size)
            assertEquals(18_922_569L, staged.sumOf { it.bytes })
            staged.forEach { track ->
                MediaMetadataRetriever().use { retriever ->
                    retriever.setDataSource(File(dir, track.path).absolutePath)
                    assertTrue((retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) > 0)
                }
            }
        } finally { dir.deleteRecursively() }
    }
}
