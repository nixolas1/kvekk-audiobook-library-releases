package app.mybooks.sources.kobo

import app.mybooks.sources.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import java.net.URLDecoder

/** Public storefront markup fixtures only; no account or paid-media protocol is used. */
class KoboSourceTest {
    private val product = "https://www.kobo.com/NO/en/audiobook/d52dbe88-6646-4d79-818e-9031bdd6426a"
    private val search = """<html><a href="$product?tracking=fixture"><span class="title">Automatic Noodle</span></a>
        <a href="$product">Automatic Noodle</a><a href="https://evil.test/audiobook/not-kobo">Other</a>
        <a href="https://www.kobo.com/ebook/another-edition">Another edition</a></html>"""

    @Test fun storefrontSearchKeepsOnlyCanonicalKoboAudiobookIdentities() {
        val book = KoboSource.parseSearch(search, KoboSource.searchUrl("Automatic Noodle")).single()
        assertEquals("kobo", book.sourceId)
        assertEquals("d52dbe88-6646-4d79-818e-9031bdd6426a", book.id)
        assertEquals(product, book.sourceUrl)
        assertEquals("Automatic Noodle", book.title)
        assertEquals("Unknown author", book.author)
        assertNull(book.audioUrl); assertNull(book.priceLabel); assertNull(book.narrator)
    }

    @Test fun challengeAndChangedStorefrontAreErrorsWhileExplicitNoResultsIsEmpty() {
        for (html in listOf("<title>Just a moment...</title>", "<form id='challenge-form'></form>",
            "<html>Checking your browser</html>", "<html>Unexpected new store layout</html>")) {
            try { KoboSource.parseSearch(html, KoboSource.searchUrl("Fixture")); fail("Unavailable catalog became empty results") }
            catch (_: SourceException.SourceChanged) { }
        }
        assertTrue(KoboSource.parseSearch("<html>No results</html>", KoboSource.searchUrl("Fixture")).isEmpty())
    }

    @Test fun productLinkPolicyRejectsAccountsCredentialsOtherOriginsAndEbooks() {
        assertEquals(product, KoboSource.productUrl("$product?tracking=fixture#sample"))
        for (url in listOf("http://www.kobo.com/audiobook/title", "https://evil.test/audiobook/title",
            "https://www.kobo.com.evil.test/audiobook/title", "https://user:secret@www.kobo.com/audiobook/title",
            "https://www.kobo.com:444/audiobook/title", "https://www.kobo.com/ebook/title", "https://www.kobo.com/library"))
            assertNull(KoboSource.productUrl(url))
    }

    @Test fun productMetadataNeverCreatesAnAudioDownloadOrInventsPriceOrEntitlement() {
        val html = """<h1>Automatic Noodle</h1><a href="/author/annalee-newitz">Annalee Newitz</a>
            <a href="/narrator/em-grosland">Em Grosland</a><p>Language: English Book ID: 9781250395627 4.2 Hours</p>
            <audio src="https://cdn.kobo.com/sample.mp3"></audio><span>Buy now $9.99</span>"""
        val book = KoboSource.parseProduct(html, product)
        assertEquals("Annalee Newitz", book.author); assertEquals("Em Grosland", book.narrator)
        assertEquals("9781250395627", book.isbn)
        assertEquals("English", book.language)
        assertEquals(15_120_000L, book.durationMs)
        assertNull(book.audioUrl); assertNull(book.audioKind); assertNull(book.priceLabel)
        assertEquals(product, book.sourceUrl)
    }

    @Test fun publicSearchEncodesQueryAndReportsRejectedNetworkResponses() = runBlocking {
        val requests = mutableListOf<String>()
        val source = KoboSource(HttpFetcher { url, hosts ->
            requests += url
            assertEquals(setOf("www.kobo.com", "kobo.com"), hosts)
            FetchResult(200, search)
        })
        assertEquals(1, source.search("  Automatic   Noodle & Æther ").size)
        assertTrue(URLDecoder.decode(URI(requests.single()).rawQuery, "UTF-8").contains("query=Automatic Noodle & Æther"))
        assertTrue(requests.single().endsWith("&fcmedia=AudioBook"))
        val denied = KoboSource(HttpFetcher { _, _ -> FetchResult(403, "Denied") })
        try { denied.search("Automatic Noodle"); fail("Rejected request accepted") }
        catch (_: SourceException.SourceChanged) { }
    }
}
