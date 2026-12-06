package app.mybooks.sources.libro

import app.mybooks.sources.*
import org.json.JSONObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Exact public endpoint shape, with short synthetic quotes replacing the booksellers' copy. */
class LibroExtrasTest {
    private val isbn = "9780593825969"
    private val book = CatalogBook(LibroSource.ID, isbn, "A Witch's Guide to Magical Innkeeping", "Sangu Mandanna")
    private fun detail(extra: String) = """{"data":{"audiobook":{"isbn":$isbn,"title":"A Witch's Guide to Magical Innkeeping","authors":["Sangu Mandanna"],"recommendations":[$extra]},"sample_url":"https://samples.libro.fm/${isbn}_sample.m4a"}}"""
    @Test fun readsExactSampleAndAttributedQuotesWithoutConfusingSampleAndFullAudio() {
        val result = LibroSource.enrichCatalogDetail(book, detail("""{"review":"<em>Warm</em> &amp; wonderful fixture quote.","reviewer":"Fixture reader","org":"Fixture bookshop","org_logo_url":"https://att.libro.fm/image"}"""))
        assertEquals(AudioPreview(LibroSource.ID, isbn, "https://samples.libro.fm/${isbn}_sample.m4a", LibroSource.productUrl(isbn)), result.preview)
        assertNull(result.preview?.durationMs)
        assertNull(result.audioUrl)
        val quote = result.booksellerRecommendations.single()
        assertEquals("Warm & wonderful fixture quote.", quote.text)
        assertEquals("Fixture reader", quote.person)
        assertEquals("Fixture bookshop", quote.bookshop)
        assertEquals(LibroSource.productUrl(isbn), quote.sourceUrl)
        assertEquals(isbn, quote.recordingId)
    }
    @Test fun capsDistinctAttributedRecommendationsAndOmitsMissingAttribution() {
        val quotes = (1..5).map { """{"review":"Fixture quote $it","reviewer":"Reader","org":"Bookshop"}""" }
        val invalid = """{"review":"Unattributed","reviewer":"","org":""}"""
        val result = LibroSource.enrichCatalogDetail(book, detail((listOf(invalid, quotes.first()) + quotes).joinToString(",")))
        assertEquals(3, result.booksellerRecommendations.size)
        assertEquals(listOf("Fixture quote 1", "Fixture quote 2", "Fixture quote 3"), result.booksellerRecommendations.map { it.text })
    }
    @Test fun foreignRecordingCannotSupplyQuotesOrPreview() {
        assertEquals(book, LibroSource.enrichCatalogDetail(book, detail("").replace(isbn, "9781399709927")))
        assertNull(LibroParser.preview("https://samples.libro.fm/9781399709927_sample.m4a", isbn))
    }
    @Test fun selectedResultBeyondFirstFiveLoadsItsExtrasOnceAndPreservesOwnedLabel() = runBlocking {
        var detailCalls = 0
        val searchRows = ((1..5).map { """{"isbn":"978000000000$it","title":"Other $it","authors":["Other author"]}""" } +
            """{"isbn":"$isbn","title":"A Witch's Guide to Magical Innkeeping","authors":["Sangu Mandanna"]}""").joinToString(",")
        val source = LibroSource(HttpFetcher { url, _ ->
            if (url.contains("/search?")) FetchResult(200, """{"audiobook_collection":{"audiobooks":[$searchRows]}}""")
            else { detailCalls++; FetchResult(200, detail("""{"review":"Fixture quote","reviewer":"Reader","org":"Shop"}""")) }
        })
        val late = source.search("witch").first { it.id == isbn }
        assertNull(late.preview)
        assertEquals(5, detailCalls)
        val result = source.detail(late.copy(availabilityLabel = "In your Libro.fm library"))
        assertNotNull(result.preview)
        assertEquals("In your Libro.fm library", result.availabilityLabel)
        assertEquals(6, detailCalls)
        source.detail(late)
        assertEquals(6, detailCalls)
    }
    @Test fun missingOptionalExtrasAreAlsoCached() = runBlocking {
        var requests = 0
        val source = LibroSource(HttpFetcher { _, _ ->
            requests++; FetchResult(200, """{"data":{"audiobook":{"isbn":"$isbn","title":"Fixture","authors":["Author"]}}}""")
        })
        assertNull(source.detail(book).preview)
        assertTrue(source.detail(book).booksellerRecommendations.isEmpty())
        assertEquals(1, requests)
    }
    @Test fun exactPublicPriceDefaultsToUsdAndPreservesExplicitCurrencyWithoutMemberDiscount() {
        fun priced(fields: String) = LibroSource.enrichCatalogDetail(book,
            detail("").replace("\"sample_url\":", "\"purchase_info\":{$fields},\"sample_url\":"))
        assertEquals("USD 12.38", priced("\"for_sale\":true,\"price\":\"12.38\"").priceLabel)
        assertEquals("USD 10.49", priced("\"for_sale\":true,\"price\":\"10.49\",\"currency\":\"USD\"").priceLabel)
        assertEquals("USD 10.49", priced("\"for_sale\":true,\"price\":\"10.49\",\"currency\":\" \"").priceLabel)
        assertEquals("CAD 10.49", priced("\"for_sale\":true,\"price\":\"10.49\",\"currency\":\" cad \"").priceLabel)
        assertEquals("GBP 10.49", priced("\"for_sale\":true,\"price\":\"10.49\",\"price_currency\":\"gbp\"").priceLabel)
        assertNull(priced("\"for_sale\":true,\"currency\":\"USD\"").priceLabel)
        assertNull(priced("\"for_sale\":true").priceLabel)
        assertNull(priced("\"for_sale\":false,\"price\":\"10.49\",\"currency\":\"USD\"").priceLabel)
    }
    @Test fun unsupportedSamplesRemainAbsent() {
        listOf("http://samples.libro.fm/${isbn}_sample.m4a", "https://evil.test/${isbn}_sample.m4a", "https://samples.libro.fm/${isbn}.m4b", "https://samples.libro.fm/${isbn}_sample.m4a?access_token=private").forEach {
            assertNull(LibroParser.preview(it, isbn))
        }
    }
}
