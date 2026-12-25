package app.mybooks.sources

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

data class CatalogGroup(val key: String, val book: CatalogBook, val offers: List<CatalogBook>) {
    /** Work-level text/cover/series may fill gaps; recording length, narrator, size and price stay specific to the offer. */
    fun displayOffer(offer: CatalogBook): CatalogBook {
        val audible = offers.firstOrNull { it.id == offer.id &&
            it.sourceId in setOf("audible", "audible.owned") &&
            offer.sourceId in setOf("audible", "audible.owned") && it.audibleRating != null }
        return offer.copy(
            coverUrl = offer.coverUrl ?: book.coverUrl,
            description = TextSanitizer.bestDescription(listOf(offer.description, book.description)),
            series = offer.series ?: book.series,
            goodreadsRating = offer.goodreadsRating ?: book.goodreadsRating,
            goodreadsRatingCount = offer.goodreadsRatingCount ?: book.goodreadsRatingCount,
            goodreadsUrl = offer.goodreadsUrl ?: book.goodreadsUrl,
            audibleRating = offer.audibleRating ?: audible?.audibleRating,
            audibleRatingCount = offer.audibleRatingCount ?: audible?.audibleRatingCount,
            audibleUrl = offer.audibleUrl ?: audible?.audibleUrl,
        )
    }
}

/** Sources whose text is a catalog or generated blurb rather than a publisher summary for the recording. */
internal fun isMetadataCatalogSource(sourceId: String): Boolean =
    sourceId in setOf("goodreads", AudiobookDbSource.ID, "org.openlibrary.metadata", "librarything", app.mybooks.data.PickBooksFeed.STARTER_SOURCE)

fun groupCatalog(books: List<CatalogBook>): List<CatalogGroup> = books.distinctBy { it.sourceId to it.id }
    .groupBy(::catalogWorkKey).flatMap { (key, offers) -> splitConflictingPositions(key, offers) }.map { (key, offers) ->
        val primary = offers.maxBy { (if (it.coverUrl != null) 4 else 0) + (if (it.description.isNotBlank()) 2 else 0) + (if (it.durationMs > 0) 1 else 0) }
        val seriesTexts = offers.mapNotNull { it.series?.takeIf(String::isNotBlank) }
        val display = primary.copy(
            coverUrl = primary.coverUrl ?: offers.firstNotNullOfOrNull { it.coverUrl },
            description = TextSanitizer.bestWorkDescription(offers, ::isMetadataCatalogSource),
            series = primary.series ?: seriesTexts.firstOrNull { SearchRanking.seriesPosition(it) != null } ?: seriesTexts.firstOrNull(),
            goodreadsRating = offers.firstNotNullOfOrNull { it.goodreadsRating },
            goodreadsRatingCount = offers.firstNotNullOfOrNull { it.goodreadsRatingCount },
            goodreadsUrl = offers.firstNotNullOfOrNull { it.goodreadsUrl },
        )
        CatalogGroup(key, display, offers)
    }

/** Same title and author but different numeric series positions are different books; positionless offers stay in the base group. */
private fun splitConflictingPositions(key: String, offers: List<CatalogBook>): List<Pair<String, List<CatalogBook>>> {
    val positions = offers.mapNotNull { SearchRanking.seriesPosition(it.series) }.distinct()
    if (positions.size < 2) return listOf(key to offers)
    val (positioned, plain) = offers.partition { SearchRanking.seriesPosition(it.series) != null }
    return positioned.groupBy { SearchRanking.seriesPosition(it.series) }.map { (pos, group) -> "$key#$pos" to group } +
        (if (plain.isEmpty()) emptyList() else listOf(key to plain))
}

/** Failure reason for [SourceException.AuthRequired]; the UI matches on it to offer sign-in. */
internal const val SIGN_IN_REQUIRED = "Sign in required"

data class CatalogSearchBatch(val books: List<CatalogBook>, val failures: Map<String, String>, val pending: Int)

/** Each provider fails independently. Results arrive as providers finish, with bounded concurrency/time. */
suspend fun searchCatalogs(
    query: String,
    sources: List<CatalogSource>,
    timeoutMs: Long = 20_000,
    onUpdate: (CatalogSearchBatch) -> Unit = {},
    /** Topic browse: each source's [CatalogSource.browse], merged in provider order (keyword relevance would scramble a genre list). */
    browse: Boolean = false,
): CatalogSearchBatch = supervisorScope {
    val normalized = normalizeQuery(query)
    val gate = Semaphore(4)
    val found = linkedMapOf<String, List<CatalogBook>>()
    val failures = linkedMapOf<String, String>()
    val lock = Any()
    var remaining = sources.size
    val answeredEmpty = linkedSetOf<CatalogSource>()
    // Ranked across providers by relevance, not by provider order; ties are deterministic.
    fun snapshot(): CatalogSearchBatch {
        val all = sources.flatMap { found[it.info.id].orEmpty() }
        val books = if (browse) all.distinctBy { it.sourceId to it.id } else SearchRanking.rankMerged(normalized, all)
        return CatalogSearchBatch(books, failures.toMap(), remaining)
    }
    /** One bounded, timed call to [source]; [onError] decides what a thrown failure becomes (null = nothing usable). */
    suspend fun ask(source: CatalogSource, q: String, onError: (Throwable) -> List<CatalogBook>?): List<CatalogBook>? = try {
        gate.withPermit { withTimeoutOrNull(timeoutMs) { (if (browse) source.browse(q) else source.search(q)).map { it.normalizedMetadata() } } }
    } catch (e: CancellationException) { throw e }
    catch (e: Throwable) { onError(e) }
    sources.map { source -> async {
        val result = ask(source, normalized) { e ->
            synchronized(lock) { failures[source.info.id] = when (e) {
                is SourceException.AuthRequired -> SIGN_IN_REQUIRED
                is SourceException.RateLimited -> "Rate limited; try later"
                is SourceException.Unsupported -> "Topic browsing unavailable; use search"
                else -> "Source unavailable"
            } }
            emptyList()
        }
        synchronized(lock) {
            if (result == null) failures[source.info.id] = "Source timed out"
            else { found[source.info.id] = result.take(MAX_RESULTS); if (result.isEmpty() && source.info.id !in failures) answeredEmpty += source }
            remaining--
            onUpdate(snapshot())
        }
    } }.awaitAll()
    // Providers that answered "nothing" often choke on an author name in the query; retry them with the title the others agreed on.
    val retryQuery = if (browse || answeredEmpty.isEmpty()) null else SearchRanking.titleOnlyQuery(normalized, synchronized(lock) { snapshot().books })
    if (retryQuery != null) {
        val retry = synchronized(lock) { answeredEmpty.toList().also { remaining = it.size; onUpdate(snapshot()) } }
        retry.map { source -> async {
            val result = ask(source, retryQuery) { null }
            synchronized(lock) {
                if (!result.isNullOrEmpty()) found[source.info.id] = result.take(MAX_RESULTS)
                remaining--
                onUpdate(snapshot())
            }
        } }.awaitAll()
    }
    synchronized(lock) { snapshot() }
}
