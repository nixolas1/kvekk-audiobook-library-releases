package app.mybooks.data

import app.mybooks.recommendations.SeriesPick
import app.mybooks.recommendations.SeriesPicks
import app.mybooks.sources.*
import java.security.MessageDigest

/** Cached checksum-verified catalog and legacy user ranks. Derived book Likes never write back to these ranks. */
data class LitRpgPickContext(val index: SeriesPicks, val ranks: Map<String, Int>, val listenedSeriesIds: Set<String> = emptySet())

fun matchedLitRpgSeries(index: SeriesPicks, book: CatalogBook): String? = index.match(Book(
    id = book.id, title = book.title, author = book.author, sourceId = book.sourceId,
    sourceBookId = book.id, series = book.series,
))?.id

/** Explicit current Likes are positive evidence even when an older tier disagrees. */
fun derivedLitRpgRanks(context: LitRpgPickContext, liked: List<CatalogBook>): Map<String, Int> {
    val likedIds = liked.mapNotNull { matchedLitRpgSeries(context.index, it) }.toSet()
    return context.ranks.filter { (id, tier) -> id in context.index.works && tier in 0..5 } + likedIds.associateWith { context.ranks[it]?.takeIf { tier -> tier in 0..2 } ?: 1 }
}

fun litRpgFeedPicks(context: LitRpgPickContext, liked: List<CatalogBook>): List<SeriesPick> =
    context.index.recommendExcluding(derivedLitRpgRanks(context, liked), context.listenedSeriesIds).take(12)

fun litRpgFeedRequests(context: LitRpgPickContext, liked: List<CatalogBook>, known: List<CatalogBook>): List<PickFeedRequest> {
    val seedSet = liked.distinctBy(::catalogWorkKey)
    val ranks = derivedLitRpgRanks(context, seedSet)
    val preferenceKey = (ranks.toSortedMap().entries.joinToString { "${it.key}=${it.value}" } + ":" + context.listenedSeriesIds.sorted().joinToString())
    val digest = MessageDigest.getInstance("SHA-256").digest(preferenceKey.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    return litRpgFeedPicks(context, liked).map { pick ->
        val existing = known.filter { it.sourceId != PickBooksFeed.STARTER_SOURCE && matchedLitRpgSeries(context.index, it) == pick.series.id }
            .sortedWith(compareBy({ SearchRanking.seriesPosition(it.series) ?: Double.MAX_VALUE }, { it.title })).firstOrNull()
        PickFeedRequest("litrpg", "litrpg:${context.index.catalog.upstreamVersion}:$digest:${pick.series.id}",
            seed = existing, query = pick.series.id, seeds = seedSet, reason = "LitRPG · ${pick.reasons.firstOrNull()?.replace("one of your S or A picks", "a series you liked") ?: "From your series preferences"}", recommendationScore = pick.score)
    }
}

/** Resolves recommended series to real catalog books. Missing catalog means no provider request. */
class LitRpgPickFeedProvider(
    private val loadIndex: suspend () -> SeriesPicks?,
    private val search: suspend (String) -> CatalogSearchBatch,
) {
    suspend fun load(request: PickFeedRequest): PickFeedBatch {
        val index = loadIndex() ?: return PickFeedBatch(emptyList())
        val series = index.works[request.query] ?: return PickFeedBatch(emptyList())
        val known = request.seed?.takeIf { it.sourceId != PickBooksFeed.STARTER_SOURCE && matchedLitRpgSeries(index, it) == series.id }
        val batch = if (known != null) CatalogSearchBatch(listOf(known), emptyMap(), 0)
            else search("${series.title} ${series.authors.firstOrNull().orEmpty()}".trim())
        val books = batch.books.filter { it.sourceId != PickBooksFeed.STARTER_SOURCE && matchedLitRpgSeries(index, it) == series.id }
            .distinctBy(::catalogWorkKey).sortedWith(compareBy({ SearchRanking.seriesPosition(it.series) ?: Double.MAX_VALUE }, { it.title })).take(6)
        return PickFeedBatch(books, warning = if (batch.failures.isNotEmpty()) "Some LitRPG recordings could not be checked." else null,
            retryable = batch.failures.isNotEmpty())
    }
}
