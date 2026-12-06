package app.mybooks.sources.libro

import app.mybooks.sources.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.net.URLEncoder

/** Signed-out official app catalog. Public metadata never establishes account ownership. */
class LibroSource(private val fetcher: HttpFetcher = LibroCatalogFetcher(),
    private val ownedLibrary: suspend () -> List<CatalogBook> = { emptyList() }) : CatalogSource, CatalogDetailSource {
    private class CachedDetail(val book: CatalogBook, val at: Long)
    private val detailCache = LinkedHashMap<String, CachedDetail>()
    private val detailMutex = Mutex()
    override val info = SourceInfo(ID, "Libro.fm", "Search Libro.fm and listen to audiobooks you own", true)
    override val permissions = SourcePermissions(listOf("libro.fm", "covers.libro.fm", "cdn.libro.fm"), listOf("catalog.search", "acquisition.external", "acquisition.resolve"), true)
    override suspend fun search(query: String): List<CatalogBook> {
        val normalized = normalizeQuery(query)
        val terms = SearchRanking.normalize(normalized).split(' ')
        val owned = try { ownedLibrary().filter { book -> terms.all { it in SearchRanking.normalize("${book.title} ${book.author}") } } }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
        val public = try {
            val response = fetcher.get(catalogSearchUrl(normalized), HOSTS)
            val rows = parseCatalogSearch(response.requireOk())
            coroutineScope {
                rows.mapIndexed { index, book -> async {
                    if (index >= 5) book else try {
                        withTimeoutOrNull(5_000) { detail(book) } ?: book
                    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { book }
                } }.awaitAll()
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { if (owned.isEmpty()) throw error else emptyList() }
        return (owned + public).distinctBy { it.id }.take(50)
    }
    override suspend fun detail(book: CatalogBook): CatalogBook {
        require(book.sourceId == ID && Regex("[0-9]{13}").matches(book.id)) { "Choose a Libro.fm recording." }
        val cached = detailMutex.withLock { detailCache[book.id]?.takeIf { System.nanoTime() / 1_000_000 - it.at < 600_000L } }
        if (cached != null) return cached.book.copy(availabilityLabel = book.availabilityLabel ?: cached.book.availabilityLabel)
        val result = withTimeout(5_000) {
            val response = fetcher.get(catalogDetailUrl(book.id), HOSTS)
            val body = response.requireOk()
            val row = JSONObject(body).optJSONObject("data")?.optJSONObject("audiobook")
            if (row?.opt("isbn")?.toString() != book.id) throw SourceException.SourceChanged("Libro.fm did not return this recording.")
            enrichCatalogDetail(book, body)
        }
        detailMutex.withLock {
            detailCache[book.id] = CachedDetail(result, System.nanoTime() / 1_000_000)
            while (detailCache.size > 32) detailCache.remove(detailCache.keys.first())
        }
        return result.copy(availabilityLabel = book.availabilityLabel ?: result.availabilityLabel)
    }
    companion object {
        const val ID = "librofm"
        const val LIBRARY_URL = "https://libro.fm/user/library"
        const val SEARCH_UNAVAILABLE = "Libro.fm search is unavailable. Try again later or search on Libro.fm."
        private val HOSTS = setOf("libro.fm")
        private const val API = "https://libro.fm/api/v12/explore"
        fun searchUrl(query: String) = "https://libro.fm/search?q=${URLEncoder.encode(query.trim(), "UTF-8")}"
        internal fun catalogSearchUrl(query: String) = "$API/search?q=${URLEncoder.encode(query, "UTF-8")}&page=1"
        internal fun catalogDetailUrl(isbn: String): String { require(Regex("[0-9]{13}").matches(isbn)); return "$API/audiobook_details/$isbn" }
        fun productUrl(isbn: String): String { require(Regex("[0-9]{13}").matches(isbn)); return "https://libro.fm/audiobooks/$isbn" }
        fun canonicalProduct(raw: String): String? {
            val url = raw.toHttpUrlOrNull() ?: return null
            return url.takeIf { it.isHttps && it.host == "libro.fm" && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() &&
                Regex("/audiobooks/[0-9]{13}(?:-[a-zA-Z0-9-]+)?/?").matches(it.encodedPath) }?.newBuilder()?.query(null)?.fragment(null)?.build()?.toString()
        }
        internal fun parseCatalogSearch(body: String): List<CatalogBook> {
            val rows = try { JSONObject(body).getJSONObject("audiobook_collection").getJSONArray("audiobooks") }
                catch (_: Exception) { throw SourceException.SourceChanged(SEARCH_UNAVAILABLE) }
            require(rows.length() <= 10000) { SEARCH_UNAVAILABLE }
            val parsed = (0 until rows.length()).mapNotNull { index ->
                val row = rows.optJSONObject(index) ?: return@mapNotNull null
                runCatching { LibroParser.recording(row) }.getOrNull()
            }.distinctBy { it.id }.take(50)
            if (rows.length() > 0 && parsed.isEmpty()) throw SourceException.SourceChanged(SEARCH_UNAVAILABLE)
            return parsed
        }
        /** Only the primary exact-ISBN response can supply metadata, attributed quotes and its preview. */
        internal fun enrichCatalogDetail(book: CatalogBook, body: String): CatalogBook {
            val data = JSONObject(body).optJSONObject("data") ?: return book
            val row = data.optJSONObject("audiobook") ?: return book
            val parsed = LibroParser.recording(row)
            if (parsed.id != book.id) return book
            val purchase = data.optJSONObject("purchase_info")
            val currency = listOf("currency", "price_currency").firstNotNullOfOrNull { key ->
                (purchase?.opt(key) as? String)?.trim()?.takeIf(String::isNotBlank)?.uppercase(java.util.Locale.ROOT)
            } ?: "USD"
            // Libro.fm uses the requested USD default when the public response omits currency.
            // An explicitly reported currency still belongs to this exact recording's cash offer.
            return parsed.copy(priceLabel = if (purchase?.optBoolean("for_sale", false) == true)
                app.mybooks.sources.purchase.StorefrontPrice.amount(purchase.opt("price")?.toString(), currency) else null,
                preview = LibroParser.preview(data.optString("sample_url"), book.id),
                booksellerRecommendations = LibroParser.recommendations(row, book.id))
        }
    }
}
