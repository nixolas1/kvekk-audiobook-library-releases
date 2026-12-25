package app.mybooks.sources.goodreads

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.DeclarativeSource
import app.mybooks.sources.SourcePackage
import app.mybooks.sources.OkHttpFetcher
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GoodreadsRelatedTest {
    @get:Rule val temporary = TemporaryFolder()
    private val seed = CatalogBook("goodreads", "53205854", "Fugitive Telemetry", "Martha Wells")
    private fun fixture() = javaClass.getResource("/goodreads/similar.json")!!.readText()
    private fun MockWebServer.bootstrap() {
        enqueue(MockResponse().setBody("""<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"apiKey":"test-public-config"}}}</script><script src="/_next/static/chunks/pages/_app-abc123.js"></script>"""))
        enqueue(MockResponse().setBody("test bundle"))
    }
    private fun MockWebServer.resolve() { enqueue(MockResponse().setBody("""{"data":{"getBookByLegacyId":{"id":"kca-test"}}}""")) }

    @Test fun `real sanitized response keeps provider order and metadata boundary`() {
        val books = GoodreadsRelated.parseSimilar(Json.parseToJsonElement(fixture()).jsonObject["data"]!!.jsonObject)
        assertEquals(listOf("228928465", "232497556", "233717212"), books.map { it.id })
        assertEquals("Matt Dinniman", books.first().author)
        assertTrue(books.all { it.audioUrl == null && it.durationMs == 0L && it.sizeBytes == 0L && it.priceLabel == null && it.narrator == null })
        assertEquals(4.6, books.first().goodreadsRating!!, .001)
    }

    @Test fun `identity rejects foreign URLs unknown authors and ambiguous matches`() = runBlocking {
        assertNull(GoodreadsRelated.legacyId(seed.copy(sourceId = "local", goodreadsUrl = "https://evil.example/book/show/123")))
        assertEquals("123", GoodreadsRelated.legacyId(seed.copy(sourceId = "local", goodreadsUrl = "https://www.goodreads.com/book/show/123-title")))
        val adapter = GoodreadsRelated(temporary.newFolder(), { listOf(seed, seed.copy(id = "123")) })
        assertTrue(adapter.load(seed.copy(sourceId = "local", id = "x")).warning!!.contains("unambiguously"))
    }

    @Test fun `decorated title matches safely and null optional metadata stays unknown`() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.bootstrap(); server.resolve(); server.enqueue(MockResponse().setBody(fixture()))
            var searched = ""
            val adapter = GoodreadsRelated(temporary.newFolder(), { query -> searched = query; listOf(seed.copy(title = "Fugitive Telemetry (The Murderbot Diaries, #6)"), seed.copy(id = "124", author = "Another Author")) }, origin = server.url("/").toString().trimEnd('/'), allowTestEndpoint = true)
            assertEquals(3, adapter.load(seed.copy(sourceId = "local", id = "x")).books.size)
            assertEquals("Fugitive Telemetry Martha Wells", searched)
            val data = Json.parseToJsonElement("""{"getSimilarBooks":{"edges":[{"node":{"legacyId":12,"title":"Title","imageUrl":null,"work":null,"primaryContributorEdge":{"node":{"name":"Author"}}}}]}}""").jsonObject
            val book = GoodreadsRelated.parseSimilar(data).single()
            assertNull(book.coverUrl); assertNull(book.goodreadsRating); assertNull(book.goodreadsRatingCount)
        } finally { server.shutdown() }
    }

    @Test fun `cache survives restart stale fallback and 429 backoff avoid extra calls`() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            var now = 1000L
            val dir = temporary.newFolder()
            fun adapter() = GoodreadsRelated(dir, { emptyList() }, origin = server.url("/").toString().trimEnd('/'), clock = { now }, allowTestEndpoint = true)
            server.bootstrap(); server.resolve(); server.enqueue(MockResponse().setBody(fixture()))
            val first = adapter().load(seed)
            assertEquals(3, first.books.size)
            assertEquals(4, server.requestCount)
            val restarted = adapter()
            now += 1
            assertEquals(first, restarted.load(seed))
            assertEquals(4, server.requestCount)
            now += 8L * 24 * 60 * 60 * 1000
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "600"))
            val stale = restarted.load(seed)
            assertTrue(stale.stale); assertEquals(first.books, stale.books)
            assertTrue(stale.warning!!.contains("rate limited"))
            restarted.load(seed, true)
            assertEquals(5, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun `concurrent refreshes coalesce one provider request sequence`() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.bootstrap(); server.resolve()
            server.enqueue(MockResponse().setBody(fixture()).setBodyDelay(100, java.util.concurrent.TimeUnit.MILLISECONDS))
            val adapter = GoodreadsRelated(temporary.newFolder(), { emptyList() }, origin = server.url("/").toString().trimEnd('/'), allowTestEndpoint = true)
            val results = listOf(async { adapter.load(seed, true) }, async { adapter.load(seed, true) }).awaitAll()
            assertEquals(results[0], results[1]); assertEquals(4, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun `concurrent errors coalesce but a later refresh retries at the same clock time`() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.bootstrap()
            val errorBody = """{"errors":[{"message":"unavailable"}],"data":null}"""
            server.enqueue(MockResponse().setBody(errorBody).setBodyDelay(100, java.util.concurrent.TimeUnit.MILLISECONDS))
            server.enqueue(MockResponse().setBody(errorBody))
            val adapter = GoodreadsRelated(temporary.newFolder(), { emptyList() }, origin = server.url("/").toString().trimEnd('/'), clock = { 1000L }, allowTestEndpoint = true)
            val results = listOf(async { adapter.load(seed, true) }, async { adapter.load(seed, true) }).awaitAll()
            assertNotNull(results[0].warning)
            assertEquals(results[0], results[1]); assertEquals(3, server.requestCount)
            assertNotNull(adapter.load(seed, true).warning)
            assertEquals(4, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun `graphql errors and challenge status never become empty success`() = runBlocking {
        for (status in listOf(200, 202)) {
            val server = MockWebServer(); server.start()
            try {
                server.bootstrap()
                server.enqueue(MockResponse().setResponseCode(status).setBody("""{"errors":[{"message":"provider error"}],"data":null}"""))
                val result = GoodreadsRelated(temporary.newFolder(), { emptyList() }, origin = server.url("/").toString().trimEnd('/'), allowTestEndpoint = true).load(seed)
                assertNotNull(result.warning); assertTrue(result.books.isEmpty()); assertFalse(result.stale)
            } finally { server.shutdown() }
        }
    }

    @Test fun `403 refreshes public configuration only once`() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.bootstrap(); server.enqueue(MockResponse().setResponseCode(403))
            server.bootstrap(); server.enqueue(MockResponse().setResponseCode(403))
            val result = GoodreadsRelated(temporary.newFolder(), { emptyList() }, origin = server.url("/").toString().trimEnd('/'), allowTestEndpoint = true).load(seed)
            assertNotNull(result.warning); assertEquals(6, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun `public configuration persists across restarts and is re-scraped after a day`() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            var now = 1000L
            val dir = temporary.newFolder()
            fun adapter() = GoodreadsRelated(dir, { emptyList() }, origin = server.url("/").toString().trimEnd('/'), clock = { now }, allowTestEndpoint = true)
            server.bootstrap(); server.resolve(); server.enqueue(MockResponse().setBody(fixture()))
            assertEquals(3, adapter().load(seed).books.size)
            assertEquals(4, server.requestCount)
            // Only the public endpoint and API key are stored, never cookies or account data.
            val stored = Json.parseToJsonElement(File(dir, "config.json").readText()).jsonObject
            assertEquals(setOf("endpoint", "apiKey", "savedAt"), stored.keys)
            assertEquals("test-public-config", stored["apiKey"]!!.jsonPrimitive.content)
            now += 1
            server.resolve(); server.enqueue(MockResponse().setBody(fixture()))
            assertEquals(3, adapter().load(seed, true).books.size)
            assertEquals(6, server.requestCount)
            now += 25L * 60 * 60 * 1000
            server.bootstrap(); server.resolve(); server.enqueue(MockResponse().setBody(fixture()))
            assertEquals(3, adapter().load(seed, true).books.size)
            assertEquals(10, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun `401 invalidates persisted configuration refreshes once and a later retry recovers`() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val dir = temporary.newFolder()
            fun adapter() = GoodreadsRelated(dir, { emptyList() }, origin = server.url("/").toString().trimEnd('/'), clock = { 1000L }, allowTestEndpoint = true)
            server.bootstrap(); server.resolve(); server.enqueue(MockResponse().setBody(fixture()))
            assertEquals(3, adapter().load(seed).books.size)
            val file = File(dir, "config.json")
            assertTrue(file.isFile)
            server.enqueue(MockResponse().setResponseCode(401))
            server.bootstrap(); server.enqueue(MockResponse().setResponseCode(403))
            val restarted = adapter()
            assertNotNull(restarted.load(seed, true).warning)
            assertEquals(8, server.requestCount)
            assertFalse(file.exists())
            server.bootstrap(); server.resolve(); server.enqueue(MockResponse().setBody(fixture()))
            val recovered = restarted.load(seed, true)
            assertNull(recovered.warning); assertEquals(3, recovered.books.size)
            assertEquals(12, server.requestCount)
            assertTrue(file.isFile)
        } finally { server.shutdown() }
    }

    @Test fun `202 challenge is reported honestly cools down automatic requests and never loops`() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            var now = 1000L
            val adapter = GoodreadsRelated(temporary.newFolder(), { emptyList() }, origin = server.url("/").toString().trimEnd('/'), clock = { now }, allowTestEndpoint = true)
            server.enqueue(MockResponse().setResponseCode(202).setBody("<html>AWS WAF challenge</html>"))
            val blocked = adapter.load(seed)
            assertEquals(1, server.requestCount)
            assertTrue(blocked.warning!!.contains("HTTP 202")); assertTrue(blocked.books.isEmpty()); assertFalse(blocked.stale)
            assertEquals("https://www.goodreads.com/book/show/53205854", blocked.openUrl)
            assertEquals(blocked.warning, adapter.load(seed).warning)
            assertEquals(1, server.requestCount)
            server.enqueue(MockResponse().setResponseCode(202))
            assertTrue(adapter.load(seed, true).warning!!.contains("HTTP 202"))
            assertEquals(2, server.requestCount)
            now += 10L * 60 * 1000 + 1
            server.enqueue(MockResponse().setResponseCode(202))
            assertTrue(adapter.load(seed).warning!!.contains("HTTP 202"))
            assertEquals(3, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun `202 on the recommendations query keeps cached books with an honest warning`() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            var now = 1000L
            val adapter = GoodreadsRelated(temporary.newFolder(), { emptyList() }, origin = server.url("/").toString().trimEnd('/'), clock = { now }, allowTestEndpoint = true)
            server.bootstrap(); server.resolve(); server.enqueue(MockResponse().setBody(fixture()))
            val first = adapter.load(seed)
            now += 8L * 24 * 60 * 60 * 1000
            server.enqueue(MockResponse().setResponseCode(202))
            val stale = adapter.load(seed)
            assertTrue(stale.stale); assertEquals(first.books, stale.books)
            assertTrue(stale.warning!!.contains("HTTP 202"))
            assertEquals("https://www.goodreads.com/book/show/53205854", stale.openUrl)
            assertEquals(5, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun `202 on the config page falls back to an older persisted configuration`() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            var now = 1000L
            val dir = temporary.newFolder()
            fun adapter() = GoodreadsRelated(dir, { emptyList() }, origin = server.url("/").toString().trimEnd('/'), clock = { now }, allowTestEndpoint = true)
            server.bootstrap(); server.resolve(); server.enqueue(MockResponse().setBody(fixture()))
            adapter().load(seed)
            now += 25L * 60 * 60 * 1000
            server.enqueue(MockResponse().setResponseCode(202))
            server.resolve(); server.enqueue(MockResponse().setBody(fixture()))
            val restarted = adapter()
            val result = restarted.load(seed, true)
            assertNull(result.warning); assertFalse(result.stale); assertEquals(3, result.books.size)
            assertEquals(7, server.requestCount)
            // The absorbed challenge must not pause this instance's later automatic loads.
            server.resolve(); server.enqueue(MockResponse().setBody(fixture()))
            assertNull(restarted.load(seed.copy(id = "42")).warning)
            assertEquals(9, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun `202 on the config page with rejected stale config does not re-hit giveaway`() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            var now = 1000L
            val dir = temporary.newFolder()
            fun adapter() = GoodreadsRelated(dir, { emptyList() }, origin = server.url("/").toString().trimEnd('/'), clock = { now }, allowTestEndpoint = true)
            server.bootstrap(); server.resolve(); server.enqueue(MockResponse().setBody(fixture()))
            adapter().load(seed)
            val savedBefore = File(dir, "config.json").readText()
            now += 25L * 60 * 60 * 1000
            // /giveaway returns 202, stale config is tried, GraphQL rejects with 401 -> must NOT re-request /giveaway.
            server.enqueue(MockResponse().setResponseCode(202))
            server.enqueue(MockResponse().setResponseCode(401))
            val result = adapter().load(seed, true)
            assertTrue(result.stale)
            assertEquals(3, result.books.size)
            assertTrue(result.warning!!.contains("HTTP 202"))
            assertEquals("https://www.goodreads.com/book/show/53205854", result.openUrl)
            assertEquals(6, server.requestCount)
            assertFalse(File(dir, "config.json").exists())
            assertTrue(savedBefore.contains("\"savedAt\":1000"))
        } finally { server.shutdown() }
    }

    @Test fun `redirects are followed only on the original origin`() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            fun adapter() = GoodreadsRelated(temporary.newFolder(), { emptyList() }, origin = server.url("/").toString().trimEnd('/'), allowTestEndpoint = true)
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://evil.example/giveaway"))
            val blocked = adapter().load(seed)
            assertEquals(1, server.requestCount)
            assertTrue(blocked.warning!!.contains("redirected"))
            assertEquals("https://www.goodreads.com/book/show/53205854", blocked.openUrl)
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/giveaway-real"))
            server.bootstrap(); server.resolve(); server.enqueue(MockResponse().setBody(fixture()))
            assertEquals(3, adapter().load(seed).books.size)
            assertEquals(6, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun `results cached before openUrl existed still decode and seeds resolve to safe Goodreads pages`() {
        val legacy = Json.decodeFromString<GoodreadsRelatedResult>("""{"books":[],"checkedAt":5,"stale":true,"warning":"Goodreads could not be refreshed."}""")
        assertTrue(legacy.stale); assertNull(legacy.openUrl)
        assertEquals("https://www.goodreads.com/book/show/53205854", GoodreadsRelated.openUrl(seed))
        assertEquals("https://www.goodreads.com/book/show/123", GoodreadsRelated.openUrl(seed.copy(sourceId = "local", goodreadsUrl = "https://www.goodreads.com/book/show/123-title")))
        assertEquals("https://www.goodreads.com/search?q=Fugitive%20Telemetry%20Martha%20Wells", GoodreadsRelated.openUrl(seed.copy(sourceId = "local", id = "x")))
        assertNull(GoodreadsRelated.openUrl(seed.copy(sourceId = "local", id = "x", title = "", author = "")))
    }

    @Test fun `live title author lookup finds recommendations for a library book`() = runBlocking {
        assumeTrue("Explicit live-provider opt in", System.getenv("MYBOOKS_LIVE_GOODREADS") == "1")
        val manifest = listOf("../marketplace/plugins/goodreads.source.json", "marketplace/plugins/goodreads.source.json")
            .map(::File).first { it.isFile }.readText()
        val source = DeclarativeSource(SourcePackage.parse(manifest), OkHttpFetcher())
        val result = GoodreadsRelated(temporary.newFolder(), source::search).load(seed.copy(sourceId = "local", id = "library-fixture"))
        assertNull(result.warning)
        assertFalse(result.stale)
        assertTrue(result.books.isNotEmpty())
    }

    @Test fun `live anonymous Kotlin adapter returns Goodreads recommendations`() = runBlocking {
        assumeTrue("Explicit live-provider opt in", System.getenv("MYBOOKS_LIVE_GOODREADS") == "1")
        val result = GoodreadsRelated(temporary.newFolder(), { emptyList() }).load(seed)
        assertNull(result.warning)
        assertFalse(result.stale)
        assertTrue(result.books.isNotEmpty())
        assertTrue(result.books.all { it.sourceId == "goodreads" && it.audioUrl == null })
    }
}
