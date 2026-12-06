package app.mybooks.sources.hoopla

import app.mybooks.sources.BrowseTopic
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.SourceException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class HooplaSourceTest {
    private lateinit var server: MockWebServer
    private lateinit var client: HooplaClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = HooplaClient(OkHttpClient(), server.url("/"), allowCustomGatewayForTests = true)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun anonymousSearchTopicsBrowseAndDetailWorkWithoutInventingAvailability() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "data": {
                    "search": {
                      "found": 1,
                      "hits": [
                        {
                          "id": "1445566",
                          "title": "Leviathan Wakes",
                          "artKey": "expanse_01",
                          "licenseType": "PPU",
                          "seconds": 74700,
                          "releaseDate": "2011-06-15",
                          "isbn": "9781611131482",
                          "kind": { "id": "8", "name": "AUDIOBOOK" },
                          "authors": [{ "name": "James S. A. Corey" }],
                          "readers": [{ "name": "Jefferson Mays" }],
                          "series": { "name": "The Expanse #1" }
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "data": {
                    "title": {
                      "id": "1445566",
                      "title": "Leviathan Wakes",
                      "subtitle": "Book 1 of the Expanse",
                      "synopsis": "Humanity has colonized the solar system.",
                      "artKey": "expanse_01",
                      "seconds": 74700,
                      "releaseDate": "2011-06-15",
                      "isbn": "9781611131482",
                      "licenseType": "PPU",
                      "kind": { "id": "8", "name": "AUDIOBOOK" },
                      "authors": [{ "name": "James S. A. Corey" }],
                      "readers": [{ "name": "Jefferson Mays" }],
                      "publisher": { "name": "Hachette Audio" },
                      "series": { "name": "The Expanse #1" }
                    }
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"data":{"genres":[{"id":"202070","name":"Science Fiction"}]}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "data": {
                    "search": {
                      "found": 1,
                      "hits": [
                        {
                          "id": "1445566",
                          "title": "Leviathan Wakes",
                          "artKey": "../evil",
                          "licenseType": "EST",
                          "seconds": 74700,
                          "kind": { "id": "8", "name": "AUDIOBOOK" },
                          "authors": [{ "name": "James S. A. Corey" }]
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val source = HooplaSource(client = client, authTokenProvider = { null })
        assertEquals("hoopla", source.info.id)
        assertTrue(source.info.builtIn)

        val searchResults = source.search("Leviathan Wakes")
        assertEquals(1, searchResults.size)
        val first = searchResults.single()
        assertEquals("https://marvel-b1-cdn.bc0a.com/f00000000280066/cover.hoopladigital.com/expanse_01_540.jpeg", first.coverUrl)
        assertEquals("https://www.hoopladigital.com/audiobook/-/1445566", first.sourceUrl)
        assertEquals(74_700_000L, first.durationMs)
        assertEquals("Jefferson Mays", first.narrator)
        assertEquals("The Expanse #1", first.series)
        assertNull(first.availabilityLabel)

        val detailed = source.detail(first)
        assertTrue(detailed.description.contains("Humanity has colonized the solar system."))
        assertNull(detailed.availabilityLabel)

        val topics = source.topics()
        assertEquals(listOf(BrowseTopic("hoopla", "202070", "Science Fiction", kind = "genre")), topics)

        val browsed = source.browseTopic(topics.single())
        assertEquals(1, browsed.size)
        assertNull(browsed.single().coverUrl) // rejects invalid artKey "../evil"
        assertNull(browsed.single().availabilityLabel)
    }

    @Test
    fun authenticatedSearchAndDetailSurfaceOnlyRealCirculationOrBorrowableLicenseType() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "data": {
                    "search": {
                      "found": 3,
                      "hits": [
                        { "id": "1", "title": "Instant Title", "licenseType": "PPU", "kind": { "id": "8", "name": "AUDIOBOOK" }, "authors": [{ "name": "Author A" }] },
                        { "id": "2", "title": "Flex Title", "licenseType": "EST", "kind": { "id": "8", "name": "AUDIOBOOK" }, "authors": [{ "name": "Author B" }] },
                        { "id": "3", "title": "Unknown Title", "licenseType": "UNAVAILABLE", "kind": { "id": "8", "name": "AUDIOBOOK" }, "authors": [{ "name": "Author C" }] }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "data": {
                    "title": {
                      "id": "3",
                      "title": "Unknown Title",
                      "licenseType": "PPU",
                      "kind": { "id": "8", "name": "AUDIOBOOK" },
                      "authors": [{ "name": "Author C" }],
                      "circulation": { "id": "c-3", "dueDate": "2026-12-18T00:00:00Z", "isRenewable": false }
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val source = HooplaSource(
            client = client,
            authTokenProvider = { "valid-token" },
            borrowedOverlay = {
                mapOf(
                    "1" to HooplaBorrowedBook(
                        id = "1",
                        title = "Instant Title",
                        circulation = HooplaCirculation("c-1", null, "2026-12-15T00:00:00Z", true, "PPU", "p1"),
                    ),
                )
            },
        )

        val hits = source.search("Title")
        val byId = hits.associateBy { it.id }
        assertEquals("Borrowed · due Dec 15", byId.getValue("1").availabilityLabel)
        assertEquals("Flex borrow", byId.getValue("2").availabilityLabel)
        assertNull(byId.getValue("3").availabilityLabel)

        val detail = source.detail(byId.getValue("3"))
        assertEquals("Borrowed · due Dec 18", detail.availabilityLabel)
    }

    @Test
    fun authenticatedDetailIsRefetchedSoReturnedLoansLeaveTheCachedCirculation() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "data": {
                    "title": {
                      "id": "3",
                      "title": "Unknown Title",
                      "licenseType": "PPU",
                      "kind": { "id": "8", "name": "AUDIOBOOK" },
                      "authors": [{ "name": "Author C" }],
                      "circulation": { "id": "c-3", "dueDate": "2026-12-18T00:00:00Z", "isRenewable": false }
                    }
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "data": {
                    "title": {
                      "id": "3",
                      "title": "Unknown Title",
                      "licenseType": "PPU",
                      "kind": { "id": "8", "name": "AUDIOBOOK" },
                      "authors": [{ "name": "Author C" }]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )
        val source = HooplaSource(
            client = client,
            authTokenProvider = { "valid-token" },
            patronIdProvider = { "patron-42" },
        )
        val book = CatalogBook(sourceId = "hoopla", id = "3", title = "Unknown Title", author = "Author C")

        val borrowed = source.detail(book)
        assertEquals("Borrowed · due Dec 18", borrowed.availabilityLabel)

        val returned = source.detail(book)
        assertEquals("Instant borrow", returned.availabilityLabel)
        assertEquals(2, server.requestCount)
        assertEquals("patron-42", server.takeRequest().getHeader("patron-id"))
        assertEquals("patron-42", server.takeRequest().getHeader("patron-id"))
    }

    @Test
    fun canonicalProductAndErrorMappingRejectForeignHostsAndMalformedResponses() = runBlocking {
        assertEquals(
            "https://www.hoopladigital.com/audiobook/-/123456",
            HooplaSource.canonicalProduct("https://www.hoopladigital.com/audiobook/some-slug/123456"),
        )
        assertNull(HooplaSource.canonicalProduct("https://www.hoopladigital.com.evil.test/audiobook/-/123456"))
        assertNull(HooplaSource.canonicalProduct("http://www.hoopladigital.com/audiobook/-/123456"))
        assertNull(HooplaSource.canonicalProduct("https://www.hoopladigital.com/ebook/-/123456"))

        val source = HooplaSource(client = client)
        server.enqueue(MockResponse().setResponseCode(403).setBody("Forbidden"))
        try {
            source.search("Dune")
            fail()
        } catch (_: SourceException.AuthRequired) {
        }

        server.enqueue(MockResponse().setBody("""{"data":{"search":{"found":0}}}"""))
        try {
            source.search("Dune")
            fail()
        } catch (_: SourceException.SourceChanged) {
        }
    }

    @Test
    fun detailRejectsWrongSourceId() = runBlocking {
        val source = HooplaSource(client = client)
        try {
            source.detail(CatalogBook(sourceId = "librofm", id = "123", title = "Wrong", author = "Author"))
            fail()
        } catch (_: IllegalArgumentException) {
        }
    }
}
