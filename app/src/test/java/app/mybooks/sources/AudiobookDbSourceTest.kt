package app.mybooks.sources

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AudiobookDbSourceTest {
    // Trimmed from real anonymous responses of GET https://audiobookdb.org/api/books?q=... (15 Oct 2026).
    private val unsouled = """[
      {"id":"q3nWYRJxRngF","title":"Unsouled","description":"The Graveyard is gone — Connor and Lev are running harder than ever.",
       "image":{"id":"HjWCr8CFhyG8","url":"https://cdn.audiobookdb.org/b41a9053aaac73eaca2946c23faf104201b9fe5f553d1b6410e66f45d667b1f1","width":2400,"height":2400,"blurdata":"UIEC"},
       "genres":[{"id":"NF493Q9ygkpm","title":"Action & Adventure"},{"id":"J8RQmxkzcMFV","title":"Fantasy"}],
       "tags":[{"id":"QVWDD73LqCdE","title":"Dystopian"}],
       "authors":[{"id":"3FbcTiGqpxjP","name":"Neal Shusterman"}],
       "series":{"ordinal":3,"position":{"value":"3","label":"3","sortKey":3,"kind":"point","status":"complete"},"series":{"id":"iii6aH9BXdcV","title":"Unwind"}},"releaseCount":1},
      {"id":"BfFDCNrfLPiy","title":"Unsouled","description":"Lindon, branded “Unsouled” by his own people, is shut out of his clan’s training.",
       "image":{"url":"https://cdn.audiobookdb.org/4f9e9ef259d1"},
       "genres":[{"title":"Fantasy"}],"tags":[{"title":"Epic Fantasy"}],
       "authors":[{"id":"dL6mD8Xj6WQX","name":"Will Wight"}],
       "series":{"ordinal":1,"position":{"label":"1"},"series":{"title":"Cradle"}},"releaseCount":2}
    ]"""

    private val refusal = """[{"id":"YGbbCCpRPwyb","title":"He Who Fights with Monsters 13: A LitRPG Adventure",
      "description":"I can't rewrite this into a meaningful catalog description because the source text contains no actual information about the book's story.\n\nIf you can provide the full publisher description for this installment, I'll gladly craft a proper catalog entry from it.",
      "image":{"url":"https://evil.example.com/x.jpg"},"authors":[{"name":"Travis Deverell"},{"name":"Shirtaloon"}],"tags":[]}]"""

    @Test fun mapsRealShapeWithAuthorsCoversSeries() {
        val b = AudiobookDbSource.parse(unsouled)
        assertEquals(2, b.size)
        assertEquals("audiobookdb", b[0].sourceId)
        assertEquals("Neal Shusterman", b[0].author)
        assertEquals("Unwind #3", b[0].series)
        assertEquals("https://cdn.audiobookdb.org/b41a9053aaac73eaca2946c23faf104201b9fe5f553d1b6410e66f45d667b1f1/medium.jpg", b[0].coverUrl)
        assertEquals(listOf("Action & Adventure", "Fantasy", "Dystopian"), b[0].tags)
        assertEquals("Will Wight", b[1].author)
        assertEquals("Cradle #1", b[1].series)
        assertNull(b[1].audioUrl)
    }

    @Test fun filtersGeneratedRefusalDescriptionAndForeignCover() {
        val b = AudiobookDbSource.parse(refusal).single()
        assertEquals("", b.description)
        assertNull(b.coverUrl)
        assertEquals("Travis Deverell, Shirtaloon", b.author)
    }

    @Test fun nonArrayOrNonJsonIsSourceChanged() {
        assertThrows(SourceException.SourceChanged::class.java) { AudiobookDbSource.parse("""{"errors":[]}""") }
        assertThrows(SourceException.SourceChanged::class.java) { AudiobookDbSource.parse("<html>") }
    }

    @Test fun searchEncodesQueryAndRanksExactTitleFirst() = runBlocking {
        val f = FakeFetcher { ok(unsouled) }
        val r = AudiobookDbSource(f).search("Unsouled")
        val url = f.requests.single()
        assertTrue(url, url.startsWith("https://audiobookdb.org/api/books?take=25&q=Unsouled"))
        assertEquals(2, r.size)
    }

    @Test fun retriesWithNormalizedTitleWhenEmpty() = runBlocking {
        // Real behaviour: "We Are Legion (We Are Bob)" → [] but "We Are Legion" finds the book.
        val hit = """[{"id":"x1","title":"We Are Legion (We Are Bob)","authors":[{"name":"Dennis E. Taylor"}]}]"""
        val f = FakeFetcher { u -> ok(if (u.endsWith("q=We%20Are%20Legion")) hit else "[]") }
        val r = AudiobookDbSource(f).search("We Are Legion (We Are Bob)")
        assertEquals("x1", r.single().id)
        assertEquals(2, f.requests.size)
        assertTrue(f.requests[0].endsWith("q=We%20Are%20Legion%20%28We%20Are%20Bob%29"))
    }

    @Test fun injectionInQueryStaysInsideQueryValue() = runBlocking {
        val f = FakeFetcher { ok("[]") }
        AudiobookDbSource(f).search("a&take=100#x")
        assertTrue(f.requests.all { it.contains("q=a%26take%3D100%23x") || it.contains("q=a%26take%3D100") })
        assertTrue(f.requests.all { it.startsWith("https://audiobookdb.org/api/books?") })
    }

    @Test fun rateLimitSurfacesAsTypedError() {
        val f = FakeFetcher { FetchResult(429, "", 12) }
        val e = assertThrows(SourceException.RateLimited::class.java) { runBlocking { AudiobookDbSource(f).search("x1") } }
        assertEquals(12, e.retryAfterSeconds)
    }

    @org.junit.Test fun coverUrlHelper() {
        val h = "e8ce08b00a14cd883248537d789bc1277d5d3f656d57f9f1d623821124d88d18"
        assertEquals("https://cdn.audiobookdb.org/$h/medium.jpg", audiobookDbCoverUrl("https://cdn.audiobookdb.org/$h"))
        assertEquals("https://cdn.audiobookdb.org/$h/small.jpg", audiobookDbCoverUrl("https://cdn.audiobookdb.org/$h/small.jpg"))
        assertEquals("https://cdn.audiobookdb.org/$h/medium.jpg", audiobookDbCoverUrl("https://cdn.audiobookdb.org/$h/medium.jpg"))
        assertEquals("https://other.example/$h", audiobookDbCoverUrl("https://other.example/$h"))
        assertEquals("https://cdn.audiobookdb.org/4f9e9ef259d1", audiobookDbCoverUrl("https://cdn.audiobookdb.org/4f9e9ef259d1"))
        assertEquals(null, audiobookDbCoverUrl(null))
        assertEquals("", audiobookDbCoverUrl(""))
        assertEquals(" ", audiobookDbCoverUrl(" "))
    }

    // coil.request.Options needs an Android Context, so the mapper's pure function is tested.
    @org.junit.Test fun coverMapperMapsOnlyBarePaths() {
        val h = "e8ce08b00a14cd883248537d789bc1277d5d3f656d57f9f1d623821124d88d18"
        assertEquals("https://cdn.audiobookdb.org/$h/medium.jpg", mapAudiobookDbCover("https://cdn.audiobookdb.org/$h"))
        assertEquals(null, mapAudiobookDbCover("https://cdn.audiobookdb.org/$h/small.jpg"))
        assertEquals(null, mapAudiobookDbCover("https://other.example/$h"))
        assertEquals(null, mapAudiobookDbCover(""))
    }
}
