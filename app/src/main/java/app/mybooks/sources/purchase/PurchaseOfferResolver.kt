package app.mybooks.sources.purchase

import app.mybooks.sources.*
import app.mybooks.sources.goodreads.GoodreadsRelated
import app.mybooks.sources.kobo.KoboSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import java.io.File
import java.security.MessageDigest

@Serializable enum class PurchaseFormat { AUDIOBOOK, UNKNOWN }
/** A provider-returned merchant search link. It does not assert stock, price or export rights. */
@Serializable data class PurchaseMerchant(val label: String, val url: String, val format: PurchaseFormat, val provenancePage: String)
@Serializable data class PurchaseOffers(
    val merchants: List<PurchaseMerchant> = emptyList(), val nativeOffers: List<CatalogBook> = emptyList(),
    val checkedAt: Long = 0, val stale: Boolean = false, val warning: String? = null,
)

/** Public purchase options only. Account entitlements and media never enter this cache. */
class PurchaseOfferResolver(
    private val cacheDir: File?,
    private val searchGoodreads: suspend (String) -> List<CatalogBook>,
    private val fetcher: HttpFetcher = OkHttpFetcher(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val memory = linkedMapOf<String, PurchaseOffers>()
    private val failedUntil = mutableMapOf<String, Long>()
    suspend fun load(seed: CatalogBook, nativeOffers: List<CatalogBook> = emptyList(), force: Boolean = false): PurchaseOffers = withContext(Dispatchers.IO) {
        val native = matchedNativeOffers(seed, nativeOffers)
        mutex.withLock {
            val key = catalogWorkKey(seed) + "|" + GoodreadsRelated.legacyId(seed).orEmpty()
            val file = cacheDir?.let { File(it, MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { byte -> "%02x".format(byte) } + ".json") }
            val cached = memory[key] ?: file?.let { runCatching { Json.decodeFromString<PurchaseOffers>(it.readText()) }.getOrNull() }
            if (!force && cached != null && clock() - cached.checkedAt in 0 until TTL) return@withLock cached.copy(merchants = cached.merchants.filterNot { it.label == "Kobo" }, nativeOffers = native)
            if (!force && clock() < (failedUntil[key] ?: 0)) return@withLock (cached ?: PurchaseOffers()).copy(merchants = cached?.merchants.orEmpty().filterNot { it.label == "Kobo" }, nativeOffers = native, stale = cached != null,
                warning = "Retailer links could not be refreshed. Try again later.")
            try {
                val id = GoodreadsRelated.legacyId(seed) ?: run {
                    val ids = searchGoodreads("${detailSearchTitle(seed)} ${seed.author}".take(200))
                        .filter { sameDetailWork(seed, it) }.mapNotNull { GoodreadsRelated.legacyId(it) }.distinct()
                    check(ids.size == 1) { "Goodreads purchase options could not be matched to this title and author." }
                    ids.single()
                }
                val audioId = discoverAudioEdition(id, seed)
                val selected = audioId ?: id
                val page = "https://www.goodreads.com/book/$selected/get_a_copy"
                // Goodreads Kobo links are retailer searches. Only independently matched native Kobo editions render.
                val merchants = parseMerchants(fetch(page), page, selected).filterNot { it.label == "Kobo" }
                check(merchants.isNotEmpty()) { "Goodreads did not return usable retailer links." }
                val result = PurchaseOffers(merchants = merchants, checkedAt = clock())
                failedUntil.remove(key)
                memory[key] = result
                while (memory.size > 64) memory.remove(memory.keys.first())
                if (file != null) runCatching {
                    file.parentFile?.mkdirs()
                    val temp = File(file.parentFile, file.name + ".tmp")
                    temp.writeText(Json.encodeToString(result)); check(temp.renameTo(file))
                }
                result.copy(nativeOffers = native)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                failedUntil[key] = clock() + 60_000
                (cached ?: PurchaseOffers()).copy(merchants = cached?.merchants.orEmpty().filterNot { it.label == "Kobo" }, nativeOffers = native, stale = cached != null,
                    warning = if (cached != null) "Showing saved retailer links. Current purchase options could not be refreshed."
                    else "Retailer links are unavailable. Available recording offers are shown separately.")
            }
        }
    }

    private suspend fun fetch(url: String): String {
        val response = fetcher.get(url, GOODREADS_HOSTS)
        check(response.status == 200) { "Goodreads unavailable" }
        val doc = Jsoup.parse(response.body)
        check(!doc.text().contains("verify that you're not a robot", true) && !doc.title().contains("just a moment", true)) { "Goodreads browser verification required" }
        return response.body
    }

    /** Follow only an actual editions link, then choose explicitly labelled audio within that work. */
    private suspend fun discoverAudioEdition(id: String, seed: CatalogBook): String? = try {
        val page = "https://www.goodreads.com/book/show/$id"
        val doc = Jsoup.parse(fetch(page), page)
        if (doc.select("[data-testid=bookFormat]").any { it.text().contains("audiobook", true) }) id
        else {
            val editions = doc.select("a[href]").mapNotNull { it.absUrl("href").toHttpUrlOrNull() }
                .firstOrNull { it.host in GOODREADS_HOSTS && it.encodedPath.matches(Regex("/work/editions/[0-9]+(?:[-.][^/]*)?")) }
            if (editions == null) null else {
                val html = fetch(editions.newBuilder().query(null).fragment(null).build().toString())
                parseAudioEdition(html, seed)
            }
        }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }

    companion object {
        private val GOODREADS_HOSTS = setOf("www.goodreads.com", "goodreads.com")
        private const val TTL = 6L * 60 * 60 * 1000
        private val MERCHANTS = setOf("Audible", "Amazon", "Kobo", "Apple Books", "Google Play", "Barnes & Noble")
        /** Cached merchant entries retain the same Goodreads redirect contract as freshly parsed ones. */
        fun safeMerchantUrl(merchant: PurchaseMerchant): String? {
            if (merchant.label !in MERCHANTS) return null
            val url = UrlPolicy.allowedHttpsOrNull(merchant.url, GOODREADS_HOSTS)?.toHttpUrlOrNull() ?: return null
            val page = UrlPolicy.allowedHttpsOrNull(merchant.provenancePage, GOODREADS_HOSTS)?.toHttpUrlOrNull() ?: return null
            val id = Regex("/book/show/([1-9][0-9]{0,9})(?:[.-][^/]*)?").matchEntire(page.encodedPath)?.groupValues?.get(1) ?: return null
            return url.toString().takeIf { url.encodedPath.matches(Regex("/book_link/follow/[1-9][0-9]{0,9}")) && url.queryParameterValues("book_id") == listOf(id) }
        }
        fun parseMerchants(html: String, pageUrl: String, bookId: String): List<PurchaseMerchant> {
            val base = pageUrl.toHttpUrlOrNull() ?: return emptyList()
            if (!base.isHttps || base.host !in GOODREADS_HOSTS || base.port != 443 || base.username.isNotEmpty() || base.password.isNotEmpty() || !bookId.matches(Regex("[1-9][0-9]{0,9}"))) return emptyList()
            val doc = Jsoup.parse(html, pageUrl)
            return doc.select("ol.bookLink > li > a.actionLinkLite[href]").mapNotNull { anchor ->
                val label = anchor.text().trim()
                if (label !in MERCHANTS) return@mapNotNull null
                val url = anchor.absUrl("href").toHttpUrlOrNull() ?: return@mapNotNull null
                if (!url.isHttps || url.host !in GOODREADS_HOSTS || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
                    !url.encodedPath.matches(Regex("/book_link/follow/[1-9][0-9]{0,9}")) || url.queryParameterValues("book_id") != listOf(bookId)) return@mapNotNull null
                PurchaseMerchant(label, url.toString(), if (label == "Audible") PurchaseFormat.AUDIOBOOK else PurchaseFormat.UNKNOWN, pageUrl)
            }.distinctBy { it.label }.sortedBy { if (it.format == PurchaseFormat.AUDIOBOOK) 0 else 1 }
        }
        fun parseAudioEdition(html: String, seed: CatalogBook): String? {
            val doc = Jsoup.parse(html, "https://www.goodreads.com")
            return doc.select(".elementList").firstNotNullOfOrNull { entry ->
                val format = entry.select(".format, .editionFormat, [itemprop=bookFormat], [data-testid=bookFormat]").joinToString(" ") { it.text() }
                if (!Regex("(?i)\\b(?:Audiobook|Audible Audio)\\b").containsMatchIn(format)) return@firstNotNullOfOrNull null
                val anchor = entry.selectFirst("a.bookTitle[href]") ?: return@firstNotNullOfOrNull null
                val url = anchor.absUrl("href").toHttpUrlOrNull()?.takeIf { it.isHttps && it.host in GOODREADS_HOSTS } ?: return@firstNotNullOfOrNull null
                val id = Regex("/book/show/([1-9][0-9]{0,9})(?:[.-].*)?").matchEntire(url.encodedPath)?.groupValues?.get(1) ?: return@firstNotNullOfOrNull null
                val author = entry.select("a.authorName").map { it.text() }.distinct().joinToString(", ")
                id.takeIf { sameDetailWork(seed, CatalogBook("goodreads", id, anchor.text(), author)) }
            }
        }
        fun matchedNativeOffers(seed: CatalogBook, offers: List<CatalogBook>): List<CatalogBook> = offers.filter { candidate ->
            if (!sameDetailWork(seed, candidate)) return@filter false
            val url = candidate.sourceUrl?.toHttpUrlOrNull() ?: return@filter false
            if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.port != 443) return@filter false
            when (candidate.sourceId) {
                "kobo" -> KoboSource.productUrl(url.toString()) != null && url.encodedPath.substringAfter("/audiobook/").trimEnd('/') == candidate.id
                "downpour" -> (candidate.durationMs > 0 || !candidate.narrator.isNullOrBlank()) && url.host in setOf("downpour.com", "www.downpour.com") && url.encodedPath == "/products/${candidate.id}" && candidate.id.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9-]{0,150}"))
                else -> false
            }
        }.distinctBy { "${it.sourceId}:${it.id}" }
    }
}
