package app.mybooks.companion

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class LibGenClientTest {
    @Test fun boundsMirrorFieldsAndParsesSeriesFromTheEnd() = runBlocking {
        for (label in listOf("Name 3", "Name, Book 03", "Name #3", "Name Vol. 3", "Name Volume 3", "Name №3")) {
            assertEquals("Name #3", companionSeries(label))
        }
        assertEquals("Name text", companionSeries("Name" + " ".repeat(100_000) + "text"))
        val long = "x".repeat(5000)
        val html = """<table id="tablelibgen"><tr><td><b>$long</b><a href="edition.php?id=1">$long</a></td>
            <td>$long</td><td></td><td>2000</td><td>$long</td><td>10</td><td>$long</td><td>$long</td>
            <td><a title="libgen" href="/ads.php?md5=72a90439b9594a05b4383c4b60325b2a">GET</a></td></tr></table>"""
        val row = LibGenClient(CompanionFetcher { _, _ -> html }, listOf("https://libgen.li".toHttpUrl())).search("book").single()
        assertEquals(300, row.title.length)
        assertEquals(300, row.author.length)
        assertEquals(200, row.series.length)
        assertEquals(60, row.language.length)
        assertEquals(32, row.sizeText.length)
        assertEquals(16, row.extension.length)
    }

    @Test fun parsesRealRows() = runBlocking {
        val client = LibGenClient(CompanionFetcher { _, _ -> fixture("search-fiction.html") }, listOf("https://libgen.li".toHttpUrl()))
        val rows = client.search("Earthsea")
        assertEquals(8, rows.size)
        assertEquals("The Books of Earthsea. The Complete Illustrated Edition", rows[0].title)
        assertEquals("Le Guin, Ursula K.", rows[0].author)
        assertEquals(2017, rows[0].year)
        assertEquals("20 MB", rows[0].sizeText)
        assertEquals("epub", rows[0].extension)
        assertEquals("72a90439b9594a05b4383c4b60325b2a", rows[0].md5)
        assertEquals("97809229", rows[0].fileId)
        assertEquals(rows[0].title, rows[1].title)
        assertEquals(rows[0].author, rows[1].author)
        assertEquals(2017, rows[1].year)
        assertEquals("20 MB", rows[1].sizeText)
        assertEquals("epub", rows[1].extension)
        assertEquals("f3535f851484bda98499d1b4670a9726", rows[1].md5)
    }

    @Test fun decoyFallsThroughAndHeadersAreHonest() = runBlocking {
        MockWebServer().use { first -> MockWebServer().use { second ->
            first.enqueue(MockResponse().setBody(fixture("decoy-nginx.html")))
            second.enqueue(MockResponse().setBody(fixture("search-fiction.html")))
            val client = LibGenClient(OkCompanionFetcher(setOf("localhost"), CompanionUserAgent.current()), listOf(first.url("/"), second.url("/")))
            assertEquals(8, client.search("Earthsea").size)
            val request = second.takeRequest()
            assertEquals("en", request.getHeader("Accept-Language"))
            assertTrue(request.getHeader("User-Agent")!!.startsWith("Kvekk/"))
            assertFalse(request.getHeader("User-Agent")!!.contains("Macintosh"))
            assertEquals("Earthsea", request.requestUrl!!.queryParameter("req"))
        } }
    }

    @Test fun allDecoysAreUnreachable() = runBlocking {
        val client = LibGenClient(CompanionFetcher { _, _ -> fixture("decoy-nginx.html") }, listOf("https://libgen.li".toHttpUrl(), "https://libgen.vg".toHttpUrl()))
        try { client.search("title"); fail() } catch (_: CompanionUnreachable) { }
    }

    @Test fun emptyTableIsReadable() = runBlocking {
        val client = LibGenClient(CompanionFetcher { _, _ -> "<table id='tablelibgen'></table>" }, listOf("https://libgen.li".toHttpUrl()))
        assertTrue(client.search("none").isEmpty())
    }

    @Test fun resolvesRealDownloadPage() = runBlocking {
        var referer: String? = null
        val client = LibGenClient(CompanionFetcher { _, ref -> referer = ref.toString(); fixture("ads.html") }, listOf("https://libgen.li".toHttpUrl()))
        val url = client.downloadUrl("f3535f851484bda98499d1b4670a9726")
        assertEquals("libgen.li", url.host)
        assertEquals("https", url.scheme)
        assertEquals("/get.php", url.encodedPath)
        assertEquals("f3535f851484bda98499d1b4670a9726", url.queryParameter("md5"))
        assertFalse(url.queryParameter("key").isNullOrBlank())
        assertTrue(referer!!.contains("ads.php?md5="))
    }

    @Test fun refusesForeignRedirect() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://foreign.invalid/"))
            try { OkCompanionFetcher(setOf("localhost"), "Kvekk/test").get(server.url("/"), null); fail() }
            catch (_: IOException) { }
        }
    }
}
