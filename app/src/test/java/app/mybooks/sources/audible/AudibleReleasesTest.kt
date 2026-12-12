package app.mybooks.sources.audible

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.SourceException
import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.concurrent.TimeUnit

private class ReleasesStore(initial: Map<String, String> = emptyMap()) : SecretStore {
    val m = initial.toMutableMap()
    override fun read(key: String) = m[key]
    override fun write(key: String, value: String) { m[key] = value }
    override fun delete(key: String) { m.remove(key) }
}

/** Public "new and upcoming by author" catalog query: request shape, author filtering, pagination and failures. */
class AudibleReleasesTest {
    private lateinit var server: MockWebServer
    private val hosts = mutableListOf<String>()

    @Before fun up() { server = MockWebServer().apply { start() } }
    @After fun down() { server.shutdown() }

    private fun source(store: SecretStore = ReleasesStore()) =
        AudibleSource(store, OkHttpClient(), { host -> hosts += host; server.url("/") }, { Instant.parse("2026-10-17T00:00:00Z") })

    private fun signedInStore(market: String) = ReleasesStore(mapOf(
        "audible.registration.v1" to JSONObject().put("market", market).put("adp", "A").put("key", "K")
            .put("access", "T").put("refresh", "R").put("exp", 4_000_000_000L).toString(),
    ))

    private fun product(asin: String, title: String, vararg authors: String, date: String? = null, narrator: String? = null) =
        JSONObject().put("asin", asin).put("title", title)
            .put("authors", org.json.JSONArray(authors.map { JSONObject().put("name", it) }))
            .apply {
                date?.let { put("release_date", it) }
                narrator?.let { put("narrators", org.json.JSONArray().put(JSONObject().put("name", it))) }
            }

    private fun page(vararg products: JSONObject, total: Int? = null) =
        MockResponse().setBody(JSONObject().put("products", org.json.JSONArray(products.toList()))
            .apply { total?.let { put("total_results", it) } }.toString())

    private fun fetch(author: String, s: AudibleSource = source()): List<CatalogBook> = runBlocking { s.newAudioByAuthor(author) }

    @Test fun exactDetailAddsRetailPriceToOwnedRecordingWithoutChangingOwnership() = runBlocking {
        val s = source(signedInStore(AudibleMarkets.UK.id))
        val saved = CatalogBook(AudibleSource.LIBRARY_SOURCE_ID, "1508287058", "Saved title", "Saved author")
        val product = product(saved.id, "Public title", "Public author").put("price", JSONObject()
            .put("list_price", JSONObject().put("base", 13.489999771118164).put("currency_code", "GBP").put("type", "list"))
            .put("credit_price", 1.0))
        server.enqueue(page(product))
        val detail = s.detail(saved)
        assertEquals(saved.copy(priceLabel = "GBP 13.49 retail · 1 credit"), detail)
        assertNull(s.confirmedLibraryIds.value)
        val request = server.takeRequest()
        assertEquals(saved.id, request.requestUrl!!.queryParameter("asins"))
        assertNull(request.requestUrl!!.queryParameter("keywords"))
        assertNull(request.getHeader("x-adp-signature"))
        assertEquals(listOf("api.audible.co.uk"), hosts)
    }

    @Test fun exactDetailDoesNotTransferAnotherRecordingPriceOrEraseSavedPrice() = runBlocking {
        val s = source()
        val seed = CatalogBook(AudibleSource.CATALOG_SOURCE_ID, "1508287058", "Saved", "Author", priceLabel = "USD 13.49 retail")
        server.enqueue(page(product("B000000001", "Wrong recording", "Author").put("price", JSONObject()
            .put("list_price", JSONObject().put("base", 1).put("currency_code", "USD").put("type", "list")))))
        assertEquals(seed, s.detail(seed))
        server.takeRequest()
        server.enqueue(page(product(seed.id, "Exact recording", "Author")))
        assertEquals(seed, s.detail(seed))
        server.takeRequest()
        assertEquals(seed.copy(id = "invalid"), s.detail(seed.copy(id = "invalid")))
        assertEquals(2, server.requestCount)
    }

    @Test fun requestUsesAuthorFilterNewestFirstSortAndPublicHost() {
        server.enqueue(page(product("B000000001", "Soon", "Brandon Sanderson", date = "2026-12-10")))
        fetch("  Brandon   Sanderson ")
        val url = server.takeRequest().requestUrl!!
        assertEquals("/1.0/catalog/products", url.encodedPath)
        assertEquals("Brandon Sanderson", url.queryParameter("author"))
        assertNull(url.queryParameter("keywords"))
        assertEquals("-ReleaseDate", url.queryParameter("products_sort_by"))
        assertEquals("50", url.queryParameter("num_results"))
        assertEquals("1", url.queryParameter("page"))
        assertEquals("contributors,media,product_attrs,product_desc,series,rating,sample,price", url.queryParameter("response_groups"))
        assertEquals(listOf("api.audible.com"), hosts)
    }

    @Test fun signedInMarketIsUsedAndRequestIsUnsigned() {
        server.enqueue(page(product("B000000001", "Bald", "Brandon Sanderson")))
        fetch("Brandon Sanderson", source(signedInStore("de")))
        assertEquals(listOf("api.audible.de"), hosts)
        assertNull(server.takeRequest().getHeader("x-adp-signature"))
    }

    @Test fun keepsFutureAndPastDatesNarratorAndAsinInServerOrderAndUnknownDateStaysNull() {
        server.enqueue(page(
            product("B0FUTURE01", "Forthcoming", "Brandon Sanderson", date = "2026-12-10", narrator = "Michael Kramer"),
            product("B0RECENT01", "Recent", "Brandon Sanderson", date = "2026-10-06"),
            product("B0NODATE01", "Undated", "Brandon Sanderson"),
            product("B0OLD00001", "Older", "Brandon Sanderson", date = "2020-10-17", narrator = "Kate Reading"),
        ))
        val books = fetch("Brandon Sanderson")
        assertEquals(listOf("B0FUTURE01", "B0RECENT01", "B0NODATE01", "B0OLD00001"), books.map { it.id })
        assertEquals(listOf("2026-12-10", "2026-10-06", null, "2020-10-17"), books.map { it.releaseDate })
        assertEquals(listOf("Michael Kramer", null, null, "Kate Reading"), books.map { it.narrator })
        assertTrue(books.all { it.sourceId == "audible" })
    }

    @Test fun dropsSimilarlyNamedAuthorsAndNarratorOnlyMatches() {
        server.enqueue(page(
            product("B000000001", "Mine", "Brandon Sanderson", "Manuel Viciano Delibano", date = "2026-12-10"),
            product("B000000002", "Different", "Brandon Sanders"),
            product("B000000003", "Namesake", "Brandon Sanderson Jr."),
            product("B000000004", "Narrated", "Someone Else", narrator = "Brandon Sanderson"),
            product("B000000005", "Accented", "Brändon  SANDERSON"),
        ))
        assertEquals(listOf("B000000001", "B000000005"), fetch("Brandon Sanderson").map { it.id })
    }

    @Test fun fullFirstPageTriggersExactlyOneMoreAndDeduplicatesAsins() {
        val first = (1..50).map { product("B%09d".format(it), "T$it", "Brandon Sanderson", date = "2026-01-01") }
        server.enqueue(page(*first.toTypedArray(), total = 120))
        server.enqueue(page(product("B000000050", "Dup", "Brandon Sanderson"), product("B000000999", "New", "Brandon Sanderson"), total = 120))
        val books = fetch("Brandon Sanderson")
        assertEquals(51, books.size)
        assertEquals("T50", books.first { it.id == "B000000050" }.title)
        assertEquals(2, server.requestCount)
        assertEquals("1", server.takeRequest().requestUrl!!.queryParameter("page"))
        assertEquals("2", server.takeRequest().requestUrl!!.queryParameter("page"))
    }

    @Test fun neverReadsAThirdPage() {
        val full = (1..50).map { product("B%09d".format(it), "T$it", "A B") }
        server.enqueue(page(*full.toTypedArray(), total = 500))
        server.enqueue(page(*(51..100).map { product("B%09d".format(it), "T$it", "A B") }.toTypedArray(), total = 500))
        assertEquals(100, fetch("A B").size)
        assertEquals(2, server.requestCount)
    }

    @Test fun stopsAfterOnePageWhenTotalResultsFitsIt() {
        val full = (1..50).map { product("B%09d".format(it), "T$it", "A B") }
        server.enqueue(page(*full.toTypedArray(), total = 50))
        assertEquals(50, fetch("A B").size)
        assertEquals(1, server.requestCount)
    }

    @Test fun rejectedSortOnFirstPageThrowsInsteadOfClaimingChronologicalCoverage() {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"message":"Member must satisfy enum value set"}"""))
        val e = assertThrows(SourceException.BadStatus::class.java) { fetch("Brandon Sanderson") }
        assertEquals(400, e.httpStatus)
        assertEquals(1, server.requestCount)
    }

    @Test fun laterPageFailureKeepsNewerFirstPageAndRateLimitOnFirstPageThrows() {
        server.enqueue(page(*(1..50).map { product("B%09d".format(it), "T$it", "A B") }.toTypedArray(), total = 90))
        server.enqueue(MockResponse().setResponseCode(500))
        assertEquals(50, fetch("A B").size)

        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "7"))
        val e = assertThrows(SourceException.RateLimited::class.java) { fetch("A B") }
        assertEquals(7, e.retryAfterSeconds)
    }

    @Test fun nonJsonFirstPageIsSourceChanged() {
        server.enqueue(MockResponse().setBody("<html>"))
        assertThrows(SourceException.SourceChanged::class.java) { fetch("A B") }
    }

    @Test fun blankAuthorIsInvalidAndSendsNothing() {
        assertThrows(SourceException.InvalidQuery::class.java) { fetch("   ") }
        assertThrows(SourceException.InvalidQuery::class.java) { fetch("...") }
        assertEquals(0, server.requestCount)
    }

    @Test fun cancellationStopsWithoutRequestingFurtherPages() {
        val full = (1..50).map { product("B%09d".format(it), "T$it", "A B") }
        server.enqueue(page(*full.toTypedArray(), total = 500).setBodyDelay(1, TimeUnit.SECONDS))
        server.enqueue(page(product("B000000999", "Never", "A B")))
        runBlocking {
            val s = source()
            val job = launch(Dispatchers.IO) { s.newAudioByAuthor("A B") }
            server.takeRequest(5, TimeUnit.SECONDS)
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
        }
        assertEquals(1, server.requestCount)
    }

    @Test fun existingSearchStillUsesKeywordsAndRelevanceWithoutPage() {
        server.enqueue(page(product("B000000001", "Dune", "Frank Herbert")))
        runBlocking { source().search("dune") }
        val url = server.takeRequest().requestUrl!!
        assertEquals("dune", url.queryParameter("keywords"))
        assertEquals("Relevance", url.queryParameter("products_sort_by"))
        assertNull(url.queryParameter("page"))
        assertNull(url.queryParameter("author"))
    }
}
