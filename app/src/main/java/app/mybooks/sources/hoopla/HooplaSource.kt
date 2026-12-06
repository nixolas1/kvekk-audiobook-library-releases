package app.mybooks.sources.hoopla

import app.mybooks.sources.BrowseTopic
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.CatalogDetailSource
import app.mybooks.sources.CatalogSource
import app.mybooks.sources.SourceException
import app.mybooks.sources.SourceInfo
import app.mybooks.sources.SourcePermissions
import app.mybooks.sources.normalizeQuery
import app.mybooks.sources.searchWithVariants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.net.URLEncoder

/**
 * Hoopla Digital catalog source. Supports anonymous search, genre browsing, and title detail;
 * never invents availability when signed out or without confirmed circulation / borrowable licenseType.
 */
internal class HooplaSource(
    private val client: HooplaClient = HooplaClient(),
    private val authTokenProvider: () -> String? = { null },
    private val patronIdProvider: () -> String? = { null },
    private val borrowedOverlay: suspend () -> Map<String, HooplaBorrowedBook> = { emptyMap() },
) : CatalogSource, CatalogDetailSource {

    private class CachedDetail(val book: CatalogBook, val atMs: Long)
    private class CachedTopics(val topics: List<BrowseTopic>, val atMs: Long)

    private val detailMutex = Mutex()
    private val detailCache = LinkedHashMap<Pair<String, Boolean>, CachedDetail>()
    private val topicsMutex = Mutex()
    private var cachedTopics: CachedTopics? = null

    override val info = SourceInfo(
        id = ID,
        name = NAME,
        description = DESCRIPTION,
        builtIn = true,
    )

    override val permissions = SourcePermissions(
        domains = listOf(
            HooplaClient.OFFICIAL_GATEWAY_HOST,
            "marvel-b1-cdn.bc0a.com",
            "dash.hoopladigital.com",
            "lic.drmtoday.com",
            "www.hoopladigital.com",
        ),
        capabilities = listOf(
            "catalog.search",
            "catalog.topics",
            "acquisition.external",
            "playback.stream",
        ),
        allowsExternalImages = true,
    )

    override suspend fun search(query: String): List<CatalogBook> {
        val normalized = normalizeQuery(query)
        val token = authTokenProvider()
        val authenticated = !token.isNullOrBlank()
        val patronId = if (authenticated) patronIdProvider() else null
        val overlay = if (authenticated) safeBorrowedOverlay() else emptyMap()
        return searchWithVariants(normalized) { variant ->
            val response = client.searchAudiobooks(query = variant, token = token, patronId = patronId)
            response.titles.map { title ->
                mapTitle(title, authenticated, overlay)
            }
        }
    }

    override suspend fun topics(): List<BrowseTopic> {
        val now = monotonicMs()
        val cached = topicsMutex.withLock {
            cachedTopics?.takeIf { now - it.atMs < TOPICS_TTL_MS }?.topics
        }
        if (cached != null) return cached
        val genres = client.genres(token = authTokenProvider())
        val mapped = genres.map { genre ->
            BrowseTopic(
                sourceId = ID,
                id = genre.id,
                label = genre.name,
                kind = "genre",
            )
        }
        topicsMutex.withLock {
            cachedTopics = CachedTopics(mapped, monotonicMs())
        }
        return mapped
    }

    override suspend fun browseTopic(topic: BrowseTopic): List<CatalogBook> {
        require(topic.sourceId == ID && HooplaIds.isValidSafeId(topic.id)) {
            "Choose a Hoopla genre."
        }
        val token = authTokenProvider()
        val authenticated = !token.isNullOrBlank()
        val overlay = if (authenticated) safeBorrowedOverlay() else emptyMap()
        val response = client.browseGenre(genreId = topic.id, token = token,
            patronId = if (authenticated) patronIdProvider() else null)
        return response.titles
            .map { title -> mapTitle(title, authenticated, overlay) }
            .distinctBy { it.id }
            .take(50)
    }

    override suspend fun detail(book: CatalogBook): CatalogBook {
        require(book.sourceId == ID && HooplaIds.isValidTitleId(book.id)) {
            "Choose a Hoopla audiobook."
        }
        val token = authTokenProvider()
        val authenticated = !token.isNullOrBlank()
        val cacheKey = book.id to authenticated
        val now = monotonicMs()
        // Circulation in an authenticated detail is this patron's loan state; serving it from the
        // TTL cache keeps showing Borrowed after a return or card switch. Cache anonymous metadata only.
        val cached = if (!authenticated) detailMutex.withLock {
            detailCache[cacheKey]?.takeIf { now - it.atMs < DETAIL_TTL_MS }?.book
        } else null
        if (cached != null) {
            return applyOverlay(cached, authenticated, emptyMap())
        }
        val detail = withTimeout(DETAIL_TIMEOUT_MS) {
            client.titleDetail(book.id, token = token, patronId = if (authenticated) patronIdProvider() else null)
        }
        if (detail.kind != null && !detail.kind.isAudiobook) {
            throw SourceException.SourceChanged("Hoopla returned a non-audiobook title.")
        }
        val mapped = detail.toCatalogBook(authenticated = authenticated)
        if (!authenticated) {
            detailMutex.withLock {
                detailCache[cacheKey] = CachedDetail(mapped, monotonicMs())
                while (detailCache.size > MAX_DETAIL_CACHE) {
                    detailCache.remove(detailCache.keys.first())
                }
            }
        }
        val overlay = if (authenticated) safeBorrowedOverlay() else emptyMap()
        return applyOverlay(mapped, authenticated, overlay)
    }

    private fun mapTitle(
        title: HooplaTitle,
        authenticated: Boolean,
        overlay: Map<String, HooplaBorrowedBook>,
    ): CatalogBook = applyOverlay(title.toCatalogBook(authenticated = authenticated), authenticated, overlay)

    private fun applyOverlay(
        book: CatalogBook,
        authenticated: Boolean,
        overlay: Map<String, HooplaBorrowedBook>,
    ): CatalogBook {
        if (!authenticated) return book.copy(availabilityLabel = null)
        val activeBorrow = overlay[book.id]
        return if (activeBorrow != null) {
            book.copy(availabilityLabel = activeBorrow.circulation.availabilityLabel())
        } else {
            book
        }
    }

    private suspend fun safeBorrowedOverlay(): Map<String, HooplaBorrowedBook> = try {
        borrowedOverlay()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        emptyMap()
    }

    private fun monotonicMs(): Long = System.nanoTime() / 1_000_000L

    companion object {
        const val ID = "hoopla"
        const val NAME = "Hoopla"
        const val DESCRIPTION = "Borrow instant and flex audiobooks with your public library card."
        const val MY_HOOPLA_URL = "https://www.hoopladigital.com/my/hoopla"
        private const val DETAIL_TTL_MS = 300_000L
        private const val TOPICS_TTL_MS = 600_000L
        private const val DETAIL_TIMEOUT_MS = 8_000L
        private const val MAX_DETAIL_CACHE = 32

        fun productUrl(titleId: String): String = HooplaIds.productUrl(titleId)

        fun canonicalProduct(raw: String): String? = HooplaIds.canonicalProduct(raw)

        fun searchUrl(query: String): String {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            return "https://www.hoopladigital.com/search?q=$encoded&type=audiobook"
        }
    }
}
