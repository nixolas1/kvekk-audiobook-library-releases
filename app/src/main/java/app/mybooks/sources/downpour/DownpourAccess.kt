package app.mybooks.sources.downpour

import app.mybooks.sources.CatalogBook
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import java.util.UUID

/** No absence-based entitlement inference. All positive states require an exact visible provider control. */
enum class DownpourAccessStatus { UNKNOWN, SIGNED_OUT, OWNED, UNOWNED, APP_ONLY, DOWNLOADABLE, EMPTY_LIBRARY }
data class DownpourAccess(
    val editionId: String, val session: String, val status: DownpourAccessStatus, val observedAt: Long,
    val providerEntryUrl: String? = null, val audioIsbn: String? = null,
    val signedInLibrary: Boolean = false, val emptyLibraryNotice: Boolean = false,
)

/** Ephemeral verification is bound to one visible provider session and edition, never restored as an entitlement. */
class DownpourAccessStore(private val clock: () -> Long = System::currentTimeMillis) {
    private var session: String? = null
    private val checking = mutableSetOf<String>()
    private val checkedAt = mutableMapOf<String, Long>()
    private data class EmptyCandidate(val firstSeenAt: Long, val lastSeenAt: Long, val count: Int)
    private val emptyCandidates = mutableMapOf<String, EmptyCandidate>()
    private val mutable = MutableStateFlow<Map<String, DownpourAccess>>(emptyMap())
    val states = mutable.asStateFlow()
    fun beginSession(): String = UUID.randomUUID().toString().also { session = it; mutable.value = emptyMap(); checking.clear(); checkedAt.clear(); emptyCandidates.clear() }
    private fun editionKey(book: CatalogBook) = "${book.sourceId}:${book.id}|${book.isbn.orEmpty()}"
    fun beginAutomaticCheck(book: CatalogBook): String? {
        val key = editionKey(book)
        if (book.sourceId != DownpourSource.ID || key in checking || checkedAt[key]?.let { clock() - it in 0..MAX_AGE_MS } == true) return null
        if (session == null) session = UUID.randomUUID().toString()
        checking.add(key); checkedAt[key] = clock()
        return session
    }
    fun finishAutomaticCheck(book: CatalogBook, activeSession: String? = null) { if (activeSession == null || activeSession == session) checking.remove(editionKey(book)) }
    fun isCurrentSession(activeSession: String) = session == activeSession
    fun invalidate(activeSession: String) { if (session == activeSession) { mutable.value = emptyMap(); emptyCandidates.clear() } }
    fun observe(activeSession: String, book: CatalogBook, pageUrl: String, visibleHtml: String) {
        if (activeSession != session) return
        var result = parseRenderedPage(pageUrl, visibleHtml, book, activeSession, clock())
        val key = editionKey(book)
        val previousAccess = mutable.value[book.id]
        val page = pageUrl.toHttpUrlOrNull()
        val exactProduct = page != null && page.isHttps && page.host in setOf("downpour.com", "www.downpour.com") && page.port == 443 &&
            page.username.isEmpty() && page.password.isEmpty() && page.encodedPath.trimEnd('/') == "/products/${book.id}"
        if (result.status == DownpourAccessStatus.UNKNOWN && exactProduct && previousAccess != null && previousAccess.session == activeSession &&
            previousAccess.signedInLibrary && clock() - previousAccess.observedAt in 0..MAX_AGE_MS) {
            result = result.copy(signedInLibrary = true)
        }
        if (result.emptyLibraryNotice) {
            val now = clock()
            val previous = emptyCandidates[key]?.takeIf { now - it.lastSeenAt in 0..5_000 }
            val next = if (previous == null) EmptyCandidate(now, now, 1)
                else if (now - previous.lastSeenAt >= 1_000) previous.copy(lastSeenAt = now, count = previous.count + 1) else previous
            emptyCandidates[key] = next
            if (next.count < 3 || now - next.firstSeenAt < 2_000) result = result.copy(status = DownpourAccessStatus.UNKNOWN, signedInLibrary = false)
        } else emptyCandidates.remove(key)
        if (result.status == DownpourAccessStatus.SIGNED_OUT) emptyCandidates.clear()
        if (result.signedInLibrary && !result.emptyLibraryNotice) {
            emptyCandidates.clear()
            mutable.value = mutable.value.filterValues { !it.emptyLibraryNotice }
        }
        mutable.value = if (result.status == DownpourAccessStatus.SIGNED_OUT) mapOf(book.id to result)
            else mutable.value + (book.id to result)
    }
    fun current(book: CatalogBook): DownpourAccess {
        val state = mutable.value[book.id]?.takeIf { book.sourceId == DownpourSource.ID }
        return state?.takeIf { it.session == session && it.audioIsbn == book.isbn && clock() - it.observedAt in 0..MAX_AGE_MS }
            ?: DownpourAccess(book.id, session.orEmpty(), DownpourAccessStatus.UNKNOWN, clock(), audioIsbn = book.isbn)
    }
    internal fun shouldCheckExactProduct(book: CatalogBook): Boolean {
        val access = current(book)
        return access.status == DownpourAccessStatus.UNKNOWN && access.signedInLibrary && !access.emptyLibraryNotice
    }
    fun requireDownloadable(book: CatalogBook) {
        check(current(book).status == DownpourAccessStatus.DOWNLOADABLE) { "Refresh this exact edition in your signed-in Downpour library before downloading." }
    }
    companion object {
        const val LIBRARY_URL = "https://downpour.com/pages/my-library"
        const val MAX_AGE_MS = 120_000L
        internal const val EMPTY_LIBRARY_NOTICE = "Your library is empty. Find your next favorite book in the store!"
        private val STOREFRONT_HOSTS = setOf("downpour.com", "www.downpour.com")
        fun parseRenderedPage(pageUrl: String, visibleHtml: String, book: CatalogBook, session: String, at: Long): DownpourAccess {
            fun result(status: DownpourAccessStatus, entry: String? = null, signedIn: Boolean = status in setOf(DownpourAccessStatus.OWNED, DownpourAccessStatus.UNOWNED, DownpourAccessStatus.APP_ONLY, DownpourAccessStatus.DOWNLOADABLE, DownpourAccessStatus.EMPTY_LIBRARY), emptyNotice: Boolean = false) =
                DownpourAccess(book.id, session, status, at, entry, book.isbn, signedIn, emptyNotice)
            if (book.sourceId != DownpourSource.ID) return result(DownpourAccessStatus.UNKNOWN)
            val url = pageUrl.toHttpUrlOrNull() ?: return result(DownpourAccessStatus.UNKNOWN)
            if (!url.isHttps || url.host !in STOREFRONT_HOSTS || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return result(DownpourAccessStatus.UNKNOWN)
            val doc = Jsoup.parse(visibleHtml, pageUrl)
            val library = doc.selectFirst(".shopify-section--my-library, [data-section-id*=component_my_library]")
            if (url.encodedPath == "/pages/my-library" && library != null) {
                if (library.select(".empty-state h5").any { it.text().contains("You must be signed in to access your library", true) }) return result(DownpourAccessStatus.SIGNED_OUT)
                // An explicit retailer empty-shelf notice is an observation, not per-edition nonownership.
                val unfiltered = url.query.isNullOrEmpty() && url.fragment.isNullOrEmpty() &&
                    library.attr("data-kvekk-library-filtered") != "true"
                val loading = library.attr("data-kvekk-library-loading") == "true" ||
                    library.select("[aria-busy=true], [role=progressbar], .is-loading, .loading").isNotEmpty()
                val settled = library.attr("data-kvekk-library-settled") == "true"
                val hasItems = library.attr("data-kvekk-library-has-items") == "true" ||
                    library.select(".bookshelf-data-container product-item, .bookshelf-data-container article, .bookshelf-data-container li").isNotEmpty()
                val loadedItems = library.attr("data-kvekk-library-loaded-items") == "true" ||
                    library.select(".bookshelf-data-container product-item a[href], .bookshelf-data-container article a[href], .bookshelf-data-container li a[href]").any { anchor ->
                        val product = anchor.absUrl("href").toHttpUrlOrNull()
                        product?.isHttps == true && product.host in STOREFRONT_HOSTS && product.port == 443 && product.username.isEmpty() && product.password.isEmpty() &&
                            anchor.parents().none { it.className().contains("recommend", true) || it.className().contains("related", true) } &&
                            product.encodedPath.matches(Regex("/products/[a-zA-Z0-9-]+/?"))
                    }
                val explicitEmpty = library.allElements.any { element ->
                    element.text().replace(Regex("\\s+"), " ").trim() == EMPTY_LIBRARY_NOTICE
                }
                if (unfiltered && !loading && settled && !hasItems && explicitEmpty)
                    return result(DownpourAccessStatus.EMPTY_LIBRARY, LIBRARY_URL, emptyNotice = true)
                val containers = library.select(".bookshelf-data-container product-item, .bookshelf-data-container article, .bookshelf-data-container li") +
                    doc.select("quick-buy-drawer.drawer--library .download-container")
                for (item in containers) {
                    if (item.parents().any { parent -> parent.className().contains("recommend", true) || parent.className().contains("related", true) }) continue
                    val exactHandle = item.select("a[href]").any { anchor ->
                        val link = anchor.absUrl("href").toHttpUrlOrNull()
                        link?.host in STOREFRONT_HOSTS && link?.encodedPath?.trimEnd('/') == "/products/${book.id}"
                    }
                    val statedIsbns = Regex("(?i)ISBN\\s*:?\\s*([0-9Xx-]{10,17})").findAll(item.text()).map { it.groupValues[1].replace("-", "") }.toList()
                    if (book.isbn != null && statedIsbns.any { it != book.isbn }) continue
                    val exactIsbn = book.isbn?.takeIf { it.isNotBlank() }?.let { Regex("(?<![0-9])${Regex.escape(it)}(?![0-9])").containsMatchIn(item.text()) } == true
                    if (!exactHandle && !exactIsbn) continue
                    val audioVariant = exactIsbn || item.select("[data-variant-title]").any { it.attr("data-variant-title").trim().equals("audiobook", true) } ||
                        item.select(".variant-title, .format, [data-format]").any { it.text().trim().equals("audiobook", true) || it.attr("data-format").equals("audiobook", true) } ||
                        Regex("(?i)\\bFormat\\s*:\\s*(?:audio|audiobook)\\b").containsMatchIn(item.text())
                    if (!audioVariant) continue
                    val text = item.text()
                    val entry = item.id().takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,150}")) }?.let { "$LIBRARY_URL#$it" } ?: LIBRARY_URL
                    if (text.contains("This Title is App Exclusive", true) || text.contains("only available to stream or download on the Downpour app", true)) return result(DownpourAccessStatus.APP_ONLY, entry)
                    if (text.contains("not in your library", true) || text.contains("you do not own this title", true)) return result(DownpourAccessStatus.UNOWNED, entry)
                    val download = item.select("a,button").any { control ->
                        !control.hasAttr("disabled") && control.attr("aria-disabled") != "true" &&
                            control.text().trim().matches(Regex("(?i)download(?: title| audiobook| full audiobook)?"))
                    }
                    if (download) return result(DownpourAccessStatus.DOWNLOADABLE, entry)
                    if (item.select("button[data-action=play-book]").any { !it.hasAttr("disabled") && it.attr("aria-disabled") != "true" }) return result(DownpourAccessStatus.OWNED, entry)
                }
                if (loadedItems && !loading) return result(DownpourAccessStatus.UNKNOWN, signedIn = true)
            }
            if (url.encodedPath.trimEnd('/') == "/products/${book.id}") {
                val form = doc.selectFirst("main .product-form")
                val player = form?.takeIf { it.hasClass("bookshelf-player--active") && it.parents().none { parent -> parent.className().contains("recommend", true) || parent.tagName() == "quick-buy-drawer" } }?.selectFirst("bookshelf-player")
                val sku = player?.attr("data-variant-sku").orEmpty()
                val audio = player?.attr("data-variant-title")?.trim()?.equals("audiobook", true) == true
                val play = player?.select(".bookshelf-player__container[role=region][aria-label='Audiobook Player'] button[data-action=play-book]")?.any {
                    !it.hasAttr("disabled") && it.attr("aria-disabled") != "true"
                } == true
                if (audio && sku.isNotBlank() && play) return result(DownpourAccessStatus.OWNED, LIBRARY_URL)
            }
            return result(DownpourAccessStatus.UNKNOWN)
        }
    }
}
