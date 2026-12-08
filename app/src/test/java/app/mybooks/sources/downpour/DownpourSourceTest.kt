package app.mybooks.sources.downpour

import app.mybooks.sources.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import java.net.URLDecoder

/** Public predictive-search fixture, with descriptions and tracking queries removed. */
class DownpourSourceTest {
    private fun fixture() = requireNotNull(javaClass.getResource("/downpour/automatic-noodle-suggest.json")).readText()

    @Test fun publicSearchKeepsCanonicalIdentityWithoutInventingRecordingFacts() {
        val results = DownpourSource.parseSearch(fixture())
        assertEquals(3, results.size)
        val title = results.single { it.title == "Automatic Noodle" }
        assertEquals("downpour", title.sourceId)
        assertEquals("book-jsm3", title.id)
        assertEquals("https://downpour.com/products/book-jsm3", title.sourceUrl)
        assertEquals("Unknown author", title.author)
        assertNull(title.narrator)
        assertNull("Predictive prices have no verified currency or market", title.priceLabel)
        assertNull("Public catalog previews are not downloadable books", title.audioUrl)
        assertEquals(0L, title.durationMs)
        assertEquals(0L, title.sizeBytes)
    }

    @Test fun searchEncodesNormalizedQueryAndUsesOnlyDeclaredPublicHosts() = runBlocking {
        val requests = mutableListOf<Pair<String, Set<String>>>()
        val source = DownpourSource(HttpFetcher { url, hosts ->
            requests += url to hosts
            FetchResult(200, if (URI(url).path.endsWith("suggest.json")) fixture() else "<html></html>")
        })
        val results = source.search("  Automatic   Noodle & Æther  ")
        assertTrue(results.any { it.id == "book-jsm3" })
        assertTrue(requests.isNotEmpty())
        val query = URLDecoder.decode(URI(requests.first { URI(it.first).path.endsWith("suggest.json") }.first).rawQuery, "UTF-8")
        assertTrue(query.contains("q=Automatic Noodle & Æther"))
        requests.forEach { (url, hosts) ->
            assertEquals("https", URI(url).scheme)
            assertTrue(URI(url).host in hosts)
            assertTrue(hosts.all { it in setOf("downpour.com", "www.downpour.com", "services.mybcapps.com") })
        }
    }

    @Test fun searchRejectsBlankAndOverlongQueriesBeforeNetwork() = runBlocking {
        var calls = 0
        val source = DownpourSource(HttpFetcher { _, _ -> calls++; error("No network expected") })
        for (query in listOf("  ", "a".repeat(201), "title\u0000suffix")) {
            try { source.search(query); fail("Invalid query accepted") }
            catch (_: SourceException.InvalidQuery) { }
        }
        assertEquals(0, calls)
    }

    @Test fun untrustedSearchPayloadCannotSupplyDownloadOrArbitraryProductIdentity() {
        val data = JSONObject(fixture())
        val products = data.getJSONObject("resources").getJSONObject("results").getJSONArray("products")
        val first = products.getJSONObject(0)
        first.put("audioUrl", "https://evil.test/book.mp3")
        first.put("url", "https://evil.test/products/book-jsm3")
        val safe = DownpourSource.parseSearch(data.toString()).firstOrNull { it.id == "book-jsm3" }
        if (safe != null) {
            assertEquals("https://downpour.com/products/book-jsm3", safe.sourceUrl)
            assertNull(safe.audioUrl)
        }
        first.put("handle", "../account?token=bad")
        assertTrue(DownpourSource.parseSearch(data.toString()).none { it.id.contains("..") || it.sourceUrl?.contains("token=") == true })
    }

    @Test fun explicitAudiobookDetailsEnrichRecordingWithoutUsingOtherVariantsOrPrices() {
        val seed = DownpourSource.parseSearch(fixture()).first()
        val html = """<html><div class="flex-container">By: <a class="product-meta__author-link">Sample Author</a></div>
            <div class="flex-container">Read by: <a class="product-meta__author-link">Sample Narrator</a></div>
            <div class="tab-item-content__product-details">
            <div class="product-details__col">Runtime:</div><div class="product-details__col"><span data-variant-options="hardcover">99h 59m</span><span data-variant-options="audiobook">4h 47m</span></div>
            <div class="product-details__col">Release:</div><div class="product-details__col"><span data-variant-options="audiobook">2025-08-05</span></div>
            <div class="product-details__col">Language:</div><div class="product-details__col"><span data-variant-options="audiobook">English</span><span data-variant-options="hardcover">Other</span></div>
            <div class="product-details__col">ISBN:</div><div class="product-details__col"><span data-variant-options="audiobook">9781250395627</span></div>
            </div>
            <span class="price">$14.40</span></html>"""
        val book = DownpourSource.enrichProduct(seed, html)
        assertEquals("Sample Author", book.author)
        assertEquals("Sample Narrator", book.narrator)
        assertEquals((4 * 60 + 47) * 60_000L, book.durationMs)
        assertEquals("2025-08-05", book.releaseDate)
        assertEquals("English", book.language)
        assertEquals("9781250395627", book.isbn)
        assertNull(book.priceLabel)
        assertNull(book.audioUrl)
        assertEquals(seed.sourceUrl, book.sourceUrl)
        assertEquals(seed, DownpourSource.enrichProduct(seed, "<html><div>Sample Author 12 hours $9.99</div></html>"))
    }

    // Captured 2026-11-16 from Downpour's configured public Boost endpoint, shop=572864-5.myshopify.com,
    // queries "a witch's guide to magical innkeeping" and "witch guide". Removed prices, descriptions,
    // analytics and unused IDs; retained contributor metafields, variants and misleading vendor/tags.
    private fun storefrontFixture() = requireNotNull(javaClass.getResource("/downpour/storefront-contributors.json")).readText()

    @Test fun actualStorefrontMetafieldsKeepAuthorsOnTheirOwnProductsBeyondFirstThree() {
        val books = DownpourSource.parseStorefrontSearch(storefrontFixture())
        assertEquals("Sangu Mandanna", books.first { it.id == "book-hsw2" }.author)
        assertEquals("Samara MacLaren, Sangu Mandanna", books.first { it.id == "book-hsw2" }.narrator)
        assertEquals("Gabrielle Kent, Rhianna Pratchett", books.first { it.id == "book-k9df" }.author)
        assertTrue(books.take(10).all { it.author != "Unknown author" })
        assertTrue(books.all { it.sourceUrl == DownpourSource.productUrl(it.id) && it.audioUrl == null && it.priceLabel == null })
    }

    @Test fun namedStorefrontMetadataNeedsNoDetailRequests() = runBlocking {
        val requests = mutableListOf<String>()
        val source = DownpourSource(HttpFetcher { url, hosts ->
            requests += url
            assertEquals(setOf("services.mybcapps.com"), hosts)
            FetchResult(200, storefrontFixture())
        })
        val books = source.search("a witch's guide to magical innkeeping")
        assertEquals(10, books.size)
        assertEquals(1, requests.size)
        assertEquals("Sangu Mandanna", books.first().author)
    }

    @Test fun malformedMetafieldsNeverUseVendorTagsOrOtherFormatsAsContributors() {
        val root = JSONObject(storefrontFixture())
        val product = root.getJSONArray("products").getJSONObject(0)
        product.put("vendor", "Wrong Publisher").put("tags", org.json.JSONArray().put("Wrong Person"))
        product.put("metafields", org.json.JSONArray().put(JSONObject().put("namespace", "author").put("key", "name").put("value", "not-json")))
        assertEquals("Unknown author", DownpourSource.parseStorefrontSearch(root.toString()).first().author)
        val original = JSONObject(storefrontFixture())
        original.getJSONArray("products").getJSONObject(0).getJSONArray("variants").put(JSONObject().put("title", "Hardcover"))
        assertNull(DownpourSource.parseStorefrontSearch(original.toString()).first().narrator)
        try { DownpourSource.parseStorefrontSearch("{}"); fail("Changed schema accepted as empty") }
        catch (_: SourceException.SourceChanged) { }
    }

    @Test fun predictiveFallbackEnrichesLaterResultsAndAcceptsExactWwwCanonicalAndNestedLabels() = runBlocking {
        val root = JSONObject(fixture())
        val products = root.getJSONObject("resources").getJSONObject("results").getJSONArray("products")
        products.put(JSONObject().put("handle", "book-later").put("title", "Later result"))
        val source = DownpourSource(HttpFetcher { url, _ ->
            when {
                URI(url).host == "services.mybcapps.com" -> FetchResult(503, "Unavailable")
                URI(url).path.endsWith("suggest.json") -> FetchResult(200, root.toString())
                else -> {
                    val handle = URI(url).path.substringAfterLast('/')
                    FetchResult(200, """<link rel="canonical" href="https://www.downpour.com/products/$handle?tracking=ignored"><div class="flex-container"><span>By:</span><a class="product-meta__author-link">Author $handle</a></div>""")
                }
            }
        })
        assertEquals("Author book-later", source.search("book").single { it.id == "book-later" }.author)
        val seed = DownpourSource.parseSearch(fixture()).first()
        val good = """<div class="flex-container"><span>By:</span><a class="product-meta__author-link">Exact author</a></div>"""
        for (canonical in listOf("https://evil.test/products/${seed.id}", "https://downpour.com/products/book-other", "https://downpour.com.evil.test/products/${seed.id}")) {
            assertEquals(seed, DownpourSource.enrichProduct(seed, """<link rel="canonical" href="$canonical">$good"""))
        }
    }

    @Test fun catalogFailureIsReportedButDetailFailureKeepsPublicResults() = runBlocking {
        val denied = DownpourSource(HttpFetcher { _, _ -> FetchResult(429, "<html>Try later</html>") })
        try { denied.search("Automatic Noodle"); fail("Catalog failure was hidden") }
        catch (_: SourceException.SourceChanged) { }
        val partial = DownpourSource(HttpFetcher { url, _ ->
            if (URI(url).path.endsWith("suggest.json")) FetchResult(200, fixture()) else FetchResult(503, "Unavailable")
        })
        assertEquals(DownpourSource.parseSearch(fixture()), partial.search("Automatic Noodle"))
    }
    @org.junit.Test fun storedIdentifiersHaveNonThrowingProductLinks() {
        listOf(null, "", "../other", "bad/id", "x".repeat(152)).forEach {
            org.junit.Assert.assertNull(DownpourSource.productUrlOrNull(it))
        }
        org.junit.Assert.assertEquals("https://downpour.com/products/book-example", DownpourSource.productUrlOrNull("book-example"))
    }
}
