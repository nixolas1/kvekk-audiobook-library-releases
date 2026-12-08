package app.mybooks.sources

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeclarativeSourceTest {
    private fun source(fetcher: HttpFetcher = FakeFetcher { ok("{}") }, json: String = packageJson()) =
        DeclarativeSource(SourcePackage.parse(json), fetcher)

    private val response = """
    {"items": [
      {"id": 7, "title": " Book  One ", "authors": [{"name": "A. Author"}, {"name": "B. Writer"}, {"name": "A. Author"}],
       "cover": "https://cdn.example.org/c.jpg", "audio": "https://cdn.example.org/a/book.m3u8",
       "summary": "<p>A <b>great</b> read &amp; more.</p>", "tags": ["Fantasy", "Epic"]},
      {"id": "8", "title": "Tracker", "authors": [], "cover": "https://tracker.evil.net/p.gif",
       "audio": "https://tracker.evil.net/a.mp3"},
      {"title": "No id"},
      {"id": "9", "title": "Magnet", "audio": "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=x"},
      "garbage",
      {"id": "10", "title": "Userinfo", "cover": "https://a@cdn.example.org/c.jpg"}
    ]}
    """

    @Test fun savedRecordingUsesFreshExactDetailsWhenSearchIsUnavailable() = runBlocking {
        val declaration = packageJson()
            .replace("[\"catalog.search\"]", "[\"catalog.search\", \"catalog.details\"]")
            .replace("\"search\":", "\"details\":{\"url\":\"https://api.example.org/books/{id}\",\"fields\":{\"title\":\"title\",\"audioUrl\":\"audio\"}},\"search\":")
        val fetcher = FakeFetcher { url ->
            if (url == "https://api.example.org/books/7") ok("""{"title":"Provider title","audio":"https://cdn.example.org/current.mp3"}""")
            else FetchResult(429, "Search rate limited")
        }
        val saved = CatalogBook("org.example.books", "7", "Old saved title", "Author",
            audioUrl = "https://cdn.example.org/expired.mp3", audioKind = AudioKinds.HTTP)
        val fresh = freshAcquisitionBook(source(fetcher, declaration), saved)
        assertEquals("Provider title", fresh.title)
        assertEquals("https://cdn.example.org/current.mp3", fresh.audioUrl)
        assertEquals(listOf("https://api.example.org/books/7"), fetcher.requests)
        assertTrue(AcquisitionPlanner.planFor(fresh, setOf("api.example.org", "cdn.example.org")) is AcquisitionPlan.Ready)
    }

    @Test fun savedLocatorRequiresFreshProviderResponse() = runBlocking {
        val saved = CatalogBook("org.example.books", "7", "Saved title", "Author",
            audioUrl = "https://cdn.example.org/planted.mp3", audioKind = AudioKinds.HTTP)
        val fresh = freshAcquisitionBook(source(FakeFetcher { ok(response) }), saved)
        assertEquals("https://cdn.example.org/a/book.m3u8", fresh.audioUrl)
        val absent = freshAcquisitionBook(source(FakeFetcher { ok("{\"items\":[]}") }), saved)
        assertNull(absent.audioUrl)
        assertNull(absent.audioKind)
        assertTrue(AcquisitionPlanner.planFor(absent, setOf("cdn.example.org")) is AcquisitionPlan.Unavailable)
    }

    @Test fun mapsFieldsAndSanitizes() {
        val b = source().map(response)
        assertEquals(listOf("7", "8", "9", "10"), b.map { it.id })
        val one = b[0]
        assertEquals("org.example.books", one.sourceId)
        assertEquals("Book One", one.title)
        assertEquals("A. Author, B. Writer", one.author)
        assertEquals("A great read & more.", one.description)
        assertEquals("https://cdn.example.org/c.jpg", one.coverUrl)
        assertEquals("https://cdn.example.org/a/book.m3u8", one.audioUrl)
        assertEquals(AudioKinds.HLS, one.audioKind)
        assertEquals(listOf("Fantasy", "Epic"), one.tags)
    }

    @Test fun recordingFactsAreOptionalAndSeedCountZeroIsKnown() {
        val s = source(json = packageJson(fields = """"id":"id","title":"title","sourceUrl":"page","language":"language","uploadDate":"uploaded","releaseDate":"released","seeders":"seeders""""))
        val b = s.map("""{"items":[{"id":"1","title":"T","page":"https://api.example.org/book/1","language":"English","uploaded":"2026-05-17","released":"2020-02-03","seeders":0},{"id":"2","title":"T","page":"https://evil.example/1","uploaded":"2026-02-31","seeders":-1},{"id":"3","title":"T"}]}""")
        assertEquals("https://api.example.org/book/1", b[0].sourceUrl)
        assertEquals("English", b[0].language)
        assertEquals("2026-05-17", b[0].uploadDate)
        assertEquals("2020-02-03", b[0].releaseDate)
        assertEquals(0, b[0].seeders)
        assertNull(b[1].sourceUrl); assertNull(b[1].uploadDate); assertNull(b[1].seeders)
        assertNull(b[2].language); assertNull(b[2].uploadDate); assertNull(b[2].seeders)
    }

    @Test fun dropsUndeclaredHostsAndUnsafeUrlsButKeepsBook() {
        val b = source().map(response)
        assertNull(b[1].coverUrl); assertNull(b[1].audioUrl); assertEquals("", b[1].author)
        assertNull(b[3].coverUrl)
    }

    @Test fun magnetOnlyAcceptedWhenTorrent() {
        val b = source().map(response)[2]
        assertEquals(AudioKinds.TORRENT, b.audioKind)
        val forcedHttp = source(json = packageJson(extra = "\"audioKind\": \"http\",")).map(response)[2]
        assertNull(forcedHttp.audioUrl)
    }

    @Test fun missingResultsPathIsSourceChanged() {
        assertThrows(SourceException.SourceChanged::class.java) { source().map("""{"other": []}""") }
        assertThrows(SourceException.SourceChanged::class.java) { source().map("<html>") }
        assertEquals(emptyList<CatalogBook>(), source().map("""{"items": []}"""))
    }

    @Test fun fallbackPathsUsedInOrder() {
        val s = source(json = packageJson(fields = "\"id\": \"id\", \"title\": [\"title\", \"name\"]"))
        assertEquals("N", s.map("""{"items":[{"id":"1","name":"N"}]}""").single().title)
    }

    @Test fun searchEncodesQueryAndStaysOnHost() = runBlocking {
        val f = FakeFetcher { ok(response) }
        source(f).search("  war & peace?  ")
        assertEquals("https://api.example.org/search?q=war%20%26%20peace%3F", f.requests.single())
    }

    @Test fun searchMapsHttpErrors() {
        fun run(status: Int, retry: Int? = null) = runBlocking { source(FakeFetcher { FetchResult(status, "", retry) }).search("x") }
        assertEquals(30, assertThrows(SourceException.RateLimited::class.java) { run(429, 30) }.retryAfterSeconds)
        assertThrows(SourceException.AuthRequired::class.java) { run(401) }
        assertEquals(503, assertThrows(SourceException.BadStatus::class.java) { run(503) }.httpStatus)
    }

    @Test fun blankQueryRejectedWithoutRequest() {
        val f = FakeFetcher { ok(response) }
        assertThrows(SourceException.InvalidQuery::class.java) { runBlocking { source(f).search("   ") } }
        assertThrows(SourceException.InvalidQuery::class.java) { runBlocking { source(f).search("x".repeat(300)) } }
        assertTrue(f.requests.isEmpty())
    }

    @Test fun resultsAreBounded() {
        val many = (1..200).joinToString(",") { """{"id":"$it","title":"T$it"}""" }
        assertEquals(MAX_RESULTS, source().map("""{"items":[$many]}""").size)
    }
}
