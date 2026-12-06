package app.mybooks.sources.libro

import app.mybooks.sources.*
import kotlinx.coroutines.runBlocking
import okhttp3.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Public API payloads captured signed out on 2026-11-16; synopsis replaced and reviews omitted. */
class LibroSourceTest {
    private val isbn = "9780593825969"
    private fun fixture(name: String) = requireNotNull(javaClass.getResource("/libro/$name.json")).readText()
    @Test fun actualPublicCatalogFindsReportedTitleAndKeepsSeparateRegionalEditions() = runBlocking {
        val requested = mutableListOf<String>()
        val source = LibroSource(HttpFetcher { url, _ ->
            requested += url
            FetchResult(200, if (url.contains("/search?")) fixture("magical-innkeeping-search") else fixture("magical-innkeeping-detail"))
        })
        val rows = source.search("a witch's guide to magical innkeeping")
        val result = rows.first { it.id == isbn }
        assertEquals("A Witch's Guide to Magical Innkeeping", result.title)
        assertEquals("Sangu Mandanna", result.author)
        assertEquals("Samara MacLaren", result.narrator)
        assertEquals(35_585_000L, result.durationMs)
        assertEquals(232_869_290L, result.sizeBytes)
        assertEquals("2025-07-15", result.releaseDate)
        assertEquals("USD 22.00", result.priceLabel)
        assertEquals("https://covers.libro.fm/9780593825969_1120.jpg", result.coverUrl)
        assertEquals(LibroSource.productUrl(isbn), result.sourceUrl)
        assertTrue(rows.any { it.id == "9781399709927" })
        assertNull(result.audioUrl) // sample_url is not full audio
        assertNotEquals("In your Libro.fm library", result.availabilityLabel)
        assertTrue(requested.first().contains("q=a+witch%27s+guide+to+magical+innkeeping&page=1"))
        assertTrue(requested.none { "/search?q=" in it && "/explore/" !in it })
    }
    @Test fun detailsNeverTransferFactsAcrossRegionalIsbns() {
        val other = LibroSource.parseCatalogSearch(fixture("magical-innkeeping-search")).first { it.id == "9781399709927" }
        assertEquals(other, LibroSource.enrichCatalogDetail(other, fixture("magical-innkeeping-detail")))
    }
    @Test fun blockedPublicSearchStillFindsOwnedMetadata() = runBlocking {
        val owned = LibroParser.owned(JSONObject("""{"isbn":"$isbn","title":"Owned recording","authors":["Fixture author"],"audiobook_info":{"narrators":["Fixture narrator"],"duration":11400}}"""))
        val source = LibroSource(HttpFetcher { _, _ -> FetchResult(403, "Forbidden") }, { listOf(owned) })
        val result = source.search("Fixture author").single()
        assertEquals("Fixture narrator", result.narrator)
        assertEquals(11_400_000L, result.durationMs)
        assertEquals("In your Libro.fm library", result.availabilityLabel)
    }
    @Test fun denialAndChangedEnvelopesDoNotMasqueradeAsEmptySearch() = runBlocking {
        try { LibroSource(HttpFetcher { _, _ -> FetchResult(403, "Forbidden") }).search("book"); fail() }
        catch (_: SourceException.AuthRequired) { }
        try { LibroSource.parseCatalogSearch("""{"error":"unavailable"}"""); fail() }
        catch (_: SourceException.SourceChanged) { }
        assertTrue(LibroSource.parseCatalogSearch("""{"audiobook_collection":{"audiobooks":[]}}""").isEmpty())
        try { LibroSource.parseCatalogSearch("""{"audiobook_collection":{"audiobooks":[{"title":"No recording ID"}]}}"""); fail() }
        catch (_: SourceException.SourceChanged) { }
    }
    @Test fun missingOptionalMetadataRemainsUnknown() {
        val result = LibroSource.parseCatalogSearch("""{"audiobook_collection":{"audiobooks":[{"isbn":9780593825969,"title":"Minimal recording","authors":["Known author"]}]}}""").single()
        assertEquals(0L, result.durationMs)
        assertEquals(0L, result.sizeBytes)
        assertNull(result.narrator)
        assertNull(result.releaseDate)
        assertNull(result.priceLabel)
    }
    @Test fun catalogTransportSendsProtocolHeaderAndHonestIdentityWithoutAccountData() {
        val input = Request.Builder().url(LibroSource.catalogSearchUrl("book"))
            .header("Authorization", "Bearer fixture-secret").header("Cookie", "private=fixture").build()
        val request = LibroCatalogFetcher.publicRequest(input)
        assertNull(request.header("Authorization"))
        assertNull(request.header("Cookie"))
        assertEquals("application/json", request.header("Accept"))
        assertEquals("7.37.4", request.header("X-LibroFm-AppVer"))
        assertTrue(request.header("User-Agent")!!.startsWith("Kvekk/"))
    }
    @Test fun productAndDeliveryPoliciesRejectAccountLeaksAndForeignOrigins() {
        assertNull(LibroSource.canonicalProduct("https://libro.fm.evil.test/audiobooks/$isbn"))
        assertNull(LibroSource.canonicalProduct("https://libro.fm/audiobooks/$isbn/preview"))
        assertFalse(LibroAccount.allowedDelivery("https://evil.test/full.m4b"))
        assertFalse(LibroAccount.allowedDelivery("https://cdn.libro.fm/book.m4b?access_token=secret"))
        assertTrue(LibroAccount.allowedDelivery("https://cdn.libro.fm/book.m4b?signature=fixture"))
    }
    @Test fun opaqueReferenceRetainsTargetAndEditionAndRejectsMalformedPayload() {
        val ref = LibroDownloadReference.encode("target", isbn)
        assertEquals("target" to isbn, LibroDownloadReference.decode(ref))
        try { LibroDownloadReference.decode("target~$isbn~wrong"); fail() } catch (_: IllegalArgumentException) { }
    }
}
