package app.mybooks.sources.purchase

import app.mybooks.sources.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class PurchaseOfferResolverTest {
    private val seed = CatalogBook("library", "local", "Automatic Noodle", "Annalee Newitz")
    private val goodreads = seed.copy(sourceId = "goodreads", id = "217388015", goodreadsUrl = "https://www.goodreads.com/book/show/217388015-automatic-noodle")
    private val page = "https://www.goodreads.com/book/217388015/get_a_copy"
    private fun fixture() = requireNotNull(javaClass.getResource("/purchase/goodreads-automatic-noodle-merchants.html")).readText()

    @Test fun actualMerchantMarkupPreservesReturnedSearchLinksAndUnknownFormats() {
        val offers = PurchaseOfferResolver.parseMerchants(fixture(), page, "217388015")
        assertEquals("Audible", offers.first().label)
        assertEquals(PurchaseFormat.AUDIOBOOK, offers.first().format)
        assertTrue(offers.any { it.label == "Amazon" && it.format == PurchaseFormat.UNKNOWN })
        assertTrue(offers.any { it.label == "Kobo" && it.format == PurchaseFormat.UNKNOWN })
        assertTrue(offers.none { it.label in setOf("AbeBooks", "Alibris", "Thriftbooks", "isbn", "title") })
        assertTrue(offers.all { it.provenancePage == page && it.url.contains("book_id=217388015") })
    }

    @Test fun foreignBookIdsAndExternalMerchantInjectionAreRejected() {
        val html = """<ol class='bookLink'>
            <li><a class='actionLinkLite' href='/book_link/follow/10?book_id=7'>Audible</a></li>
            <li><a class='actionLinkLite' href='https://evil.example/book_link/follow/10?book_id=217388015'>Audible</a></li>
            <li><a class='actionLinkLite' href='/book_link/follow/10?book_id=217388015&book_id=7'>Audible</a></li>
            </ol>"""
        assertTrue(PurchaseOfferResolver.parseMerchants(html, page, "217388015").isEmpty())
    }

    @Test fun localBookUsesTitleAuthorMatchAndDoesNotGuessGoodreadsIdentity() = runBlocking {
        val queries = mutableListOf<String>()
        val resolver = PurchaseOfferResolver(null, { query -> queries += query; listOf(goodreads) }, HttpFetcher { url, _ ->
            if (url.endsWith("get_a_copy")) FetchResult(200, fixture()) else FetchResult(403, "")
        })
        val result = resolver.load(seed)
        assertEquals(listOf("Automatic Noodle Annalee Newitz"), queries)
        assertTrue(result.merchants.isNotEmpty())
        assertFalse(result.stale)
    }

    @Test fun ambiguousWorkStopsBeforeMerchantFetch() = runBlocking {
        var requests = 0
        val resolver = PurchaseOfferResolver(null, { listOf(goodreads, goodreads.copy(id = "42", goodreadsUrl = "https://www.goodreads.com/book/show/42")) },
            HttpFetcher { _, _ -> requests++; error("No fetch expected") })
        assertTrue(resolver.load(seed).merchants.isEmpty())
        assertEquals(0, requests)
    }

    @Test fun audioEditionDiscoveryRequiresExplicitFormatAndMatchingWork() {
        // Constructed regression fixture for public editions markup; not live edition discovery evidence.
        val html = """<div class='elementList'><a class='bookTitle' href='/book/show/100'>Another Book</a><a class='authorName'>Annalee Newitz</a>Audiobook</div>
            <div class='elementList'><a class='bookTitle' href='/book/show/101'>Automatic Noodle</a><a class='authorName'>Annalee Newitz</a>Paperback. Audiobook fans loved it.</div>
            <div class='elementList'><a class='bookTitle' href='/book/show/102'>Automatic Noodle</a><a class='authorName'>Annalee Newitz</a><div class='format'>Audiobook</div></div>"""
        assertEquals("102", PurchaseOfferResolver.parseAudioEdition(html, seed))
    }

    @Test fun dynamicAudioEditionIdComesOnlyFromObservedWorkLink() = runBlocking {
        val requests = mutableListOf<String>()
        val resolver = PurchaseOfferResolver(null, { listOf(goodreads) }, HttpFetcher { url, _ ->
            requests += url
            when {
                url.contains("/book/show/") -> FetchResult(200, "<a href='/work/editions/99-noodle'>All editions</a>")
                url.contains("/work/editions/") -> FetchResult(200, "<div class='elementList'><a class='bookTitle' href='/book/show/1234'>Automatic Noodle</a><a class='authorName'>Annalee Newitz</a><div class='format'>Audiobook</div></div>")
                else -> FetchResult(200, fixture().replace("217388015", "1234"))
            }
        })
        assertTrue(resolver.load(seed).merchants.all { it.url.contains("book_id=1234") })
        assertTrue(requests.last().contains("/book/1234/get_a_copy"))
    }

    @Test fun failedRefreshRetainsSuccessfulRetailersAndFreshNativeOffersAcrossResolverRestart() = runBlocking {
        val directory = Files.createTempDirectory("purchase-offers-test").toFile()
        try {
            val first = PurchaseOfferResolver(directory, { listOf(goodreads) }, HttpFetcher { url, _ ->
                if (url.endsWith("get_a_copy")) FetchResult(200, fixture()) else FetchResult(403, "")
            }, { 1000L }).load(seed)
            val native = seed.copy(sourceId = "downpour", id = "book-jsm3", sourceUrl = "https://downpour.com/products/book-jsm3", narrator = "Em Grosland", durationMs = 15_240_000)
            val failed = PurchaseOfferResolver(directory, { error("Provider failed") }, HttpFetcher { _, _ -> error("No fetch") }, { 30_000_000L })
                .load(seed, listOf(native), force = true)
            assertEquals(first.merchants, failed.merchants)
            assertTrue(failed.stale)
            assertNotNull(failed.warning)
            assertEquals(listOf(native), failed.nativeOffers)
        } finally { directory.deleteRecursively() }
    }

    @Test fun nativeRowsRequireMatchingWorkAndExactObservedProductRoute() {
        val valid = seed.copy(sourceId = "downpour", id = "book-jsm3", sourceUrl = "https://downpour.com/products/book-jsm3", narrator = "Em Grosland", durationMs = 15_240_000)
        val candidates = listOf(valid, valid.copy(title = "Another Book"), valid.copy(sourceUrl = "https://evil.example/products/book-jsm3"),
            valid.copy(sourceUrl = "https://downpour.com/search?q=Automatic"), valid.copy(author = "Unknown author"), valid.copy(narrator = null, durationMs = 0), valid.copy(sourceId = "openlibrary"))
        assertEquals(listOf(valid), PurchaseOfferResolver.matchedNativeOffers(seed, candidates))
    }
}
