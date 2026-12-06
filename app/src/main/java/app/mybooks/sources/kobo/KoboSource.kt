package app.mybooks.sources.kobo

import app.mybooks.sources.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder

/** Storefront metadata stays separate from the signed-in audiobook library. */
class KoboSource(private val fetcher: HttpFetcher = OkHttpFetcher(),
    private val ownedLibrary: suspend () -> List<KoboBackupBook> = { emptyList() }) : CatalogSource, CatalogDetailSource {
    override val info = SourceInfo(ID, "Kobo", "Search Kobo and download eligible audiobooks you own", true)
    override val permissions = SourcePermissions(listOf("www.kobo.com", "kobo.com", "cdn.kobo.com", "auth.kobobooks.com", "storeapi.kobo.com", "storedownloads.kobo.com"), listOf("catalog.search", "acquisition.external", "acquisition.resolve"), true)

    override suspend fun search(query: String): List<CatalogBook> {
        val normalized = normalizeQuery(query)
        val owned = try { ownedLibrary().filter { book ->
            val haystack = SearchRanking.normalize("${book.title} ${book.author}")
            SearchRanking.normalize(normalized).split(' ').all { it in haystack }
        }.map { it.catalogBook() } }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { emptyList() }
        val url = searchUrl(normalized)
        val public = try {
            val response = fetcher.get(url, HOSTS)
            if (response.status != 200) throw SourceException.SourceChanged(SEARCH_UNAVAILABLE)
            parseSearch(response.body, url)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (error: Exception) { if (owned.isEmpty()) throw error else emptyList() }
        return (owned + public).distinctBy { it.id }.take(50)
    }

    override suspend fun detail(book: CatalogBook): CatalogBook {
        require(book.sourceId == ID)
        val url = book.sourceUrl?.let(::productUrl) ?: return book
        val result = lookupProduct(url)
        require(result.id == book.id) { "Kobo returned another recording." }
        return result.copy(availabilityLabel = book.availabilityLabel ?: result.availabilityLabel, priceLabel = result.priceLabel ?: book.priceLabel)
    }

    suspend fun lookupProduct(url: String): CatalogBook {
        val canonical = productUrl(url) ?: throw SourceException.InvalidQuery("Paste a Kobo audiobook product link.")
        val response = fetcher.get(canonical, HOSTS)
        if (response.status != 200) throw SourceException.SourceChanged("Kobo could not load this edition. Open it in your browser and try again later.")
        return parseProduct(response.body, canonical)
    }

    companion object {
        const val ID = "kobo"
        const val LIBRARY_URL = "https://www.kobo.com/library"
        const val SEARCH_UNAVAILABLE = "Kobo search needs browser verification or is unavailable. Open the same search in your browser, then copy an audiobook product link back here."
        private val HOSTS = setOf("www.kobo.com", "kobo.com")
        private val PRODUCT_PATH = Regex("/(?:[a-zA-Z]{2}/[a-zA-Z]{2}/)?audiobook/([a-zA-Z0-9][a-zA-Z0-9-]{0,200})/?")
        fun searchUrl(query: String): String = "https://www.kobo.com/search?query=${URLEncoder.encode(normalizeQuery(query), "UTF-8")}&fcmedia=AudioBook"
        fun productUrl(raw: String): String? {
            val url = raw.trim().toHttpUrlOrNull() ?: return null
            if (!url.isHttps || url.host !in HOSTS || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() || !PRODUCT_PATH.matches(url.encodedPath)) return null
            return url.newBuilder().query(null).fragment(null).build().toString()
        }
        private fun challenged(doc: Document): Boolean = doc.title().contains("just a moment", true) ||
            doc.select("#challenge-form, [name=cf-turnstile-response], #cf-challenge-running").isNotEmpty() ||
            doc.text().take(1500).let { it.contains("verify you are human", true) || it.contains("checking your browser", true) }

        fun parseSearch(html: String, pageUrl: String): List<CatalogBook> {
            val doc = Jsoup.parse(html, pageUrl)
            if (challenged(doc)) throw SourceException.SourceChanged(SEARCH_UNAVAILABLE)
            val books = doc.select("a[href*=/audiobook/]").mapNotNull { anchor ->
                val url = productUrl(anchor.absUrl("href")) ?: return@mapNotNull null
                val title = anchor.select("[itemprop=name], .title").first()?.text()?.trim()
                    ?: anchor.ownText().trim().takeIf { it.isNotBlank() }
                    ?: anchor.select("img[alt]").first()?.attr("alt")?.trim()
                if (title.isNullOrBlank() || title.length > 1000 || title.equals("audiobook", true) || title.equals("also available as audiobook", true)) return@mapNotNull null
                CatalogBook(ID, url.substringAfter("/audiobook/").trimEnd('/'), title, "Unknown author", sourceUrl = url,
                    availabilityLabel = "Check edition and availability on Kobo")
            }.distinctBy { it.id }.take(50)
            // A changed storefront or browser challenge must not masquerade as an empty catalog.
            if (books.isEmpty() && !Regex("(?i)(no results|0 results|couldn.t find any|no matches)").containsMatchIn(doc.text())) throw SourceException.SourceChanged(SEARCH_UNAVAILABLE)
            return books
        }

        fun parseProduct(html: String, pageUrl: String): CatalogBook {
            val url = productUrl(pageUrl) ?: throw SourceException.InvalidQuery("Invalid Kobo audiobook link.")
            val doc = Jsoup.parse(html, url)
            if (challenged(doc)) throw SourceException.SourceChanged(SEARCH_UNAVAILABLE)
            val title = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() && it.length <= 1000 }
                ?: throw SourceException.SourceChanged("Kobo did not return an audiobook title.")
            val author = doc.selectFirst("a[href*=/author/]")?.text()?.trim()?.takeIf(String::isNotBlank) ?: "Unknown author"
            val narrator = doc.selectFirst("a[href*=/narrator/]")?.text()?.trim()?.takeIf(String::isNotBlank)
            val text = doc.text()
            val isbn = Regex("(?i)\\b(?:ISBN|Book ID)\\s*:?\\s*([0-9]{13})\\b").find(text)?.groupValues?.get(1)
            val hours = Regex("(?i)\\b([0-9]{1,3}(?:\\.[0-9]{1,2})?)\\s*Hours\\b").find(text)?.groupValues?.get(1)?.toDoubleOrNull()
            val language = Regex("(?i)\\bLanguage\\s*:\\s*([A-Za-z]{2,30})\\b").find(text)?.groupValues?.get(1)
            val cover = doc.selectFirst("meta[property=og:image]")?.attr("content")?.let { UrlPolicy.allowedHttpsOrNull(it, setOf("cdn.kobo.com", "www.kobo.com", "kobo.com")) }
            return CatalogBook(ID, url.substringAfter("/audiobook/").trimEnd('/'), title, author,
                coverUrl = cover, sourceUrl = url, narrator = narrator, isbn = isbn, language = language,
                priceLabel = app.mybooks.sources.purchase.StorefrontPrice.product(doc, url),
                durationMs = hours?.let { (it * 3_600_000).toLong() } ?: 0,
                availabilityLabel = "Check your Kobo library for download availability")
        }
    }
}
