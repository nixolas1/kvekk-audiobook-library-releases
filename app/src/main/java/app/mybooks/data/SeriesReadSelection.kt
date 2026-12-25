package app.mybooks.data

import app.mybooks.sources.*

/** A series is scoped to its author: unrelated series sharing a name never join this operation. */
internal fun sameReadSeries(book: CatalogBook, seed: CatalogBook): Boolean =
    discoverySeries(seed.series)?.let { discoveryName(it) }?.let { series ->
        series == discoverySeries(book.series)?.let(::discoveryName) &&
            sameSeriesAuthors(book.author, seed.author)
    } == true

internal fun seriesReadKey(book: CatalogBook): String =
    "${catalogWorkKey(book)}|${discoverySeries(book.series)?.let(::discoveryName)}|${SearchRanking.seriesPosition(book.series)}"

internal fun seriesReadBooks(seed: CatalogBook, candidates: List<CatalogBook>): List<CatalogBook> {
    val matching = candidates.filter { sameReadSeries(it, seed) }
    val seriesName = discoverySeries(seed.series).orEmpty()
    return seriesWorkClusters(matching, seriesName).map { cluster ->
        val displayTitle = seriesWorkDisplayTitle(cluster, seriesName)
        val normalizedDisplay = SearchRanking.normalize(displayTitle)
        val representative = cluster.minWith(
            compareBy<CatalogBook>(
                { it.coverUrl.isNullOrBlank() },
                { SearchRanking.normalize(it.title) != normalizedDisplay },
                { SearchRanking.normalize(it.title).length },
                { it.title != displayTitle },
            )
        )
        val positionedSeries = representative.series?.takeIf { SearchRanking.seriesPosition(it) != null }
            ?: cluster.firstNotNullOfOrNull { book -> book.series?.takeIf { SearchRanking.seriesPosition(it) != null } }
            ?: representative.series
        representative.copy(title = displayTitle.ifBlank { representative.title }, series = positionedSeries)
    }.distinctBy(::seriesReadKey)
        .sortedWith(compareBy<CatalogBook> { SearchRanking.seriesPosition(it.series) ?: Double.MAX_VALUE }.thenBy { it.title })
}

internal data class SeriesReadPlan(val finishedIds: Set<String>, val additions: List<Book>)

/** Existing rows are only addressed by ID; their recording and playback data must never be replaced. */
internal fun planSeriesRead(existing: List<Book>, seed: CatalogBook, checked: List<CatalogBook>): SeriesReadPlan {
    val ids = mutableSetOf<String>()
    val additions = mutableListOf<Book>()
    val known = existing.toMutableList()
    val seriesName = discoverySeries(seed.series).orEmpty()
    seriesReadBooks(seed, checked).forEach { candidate ->
        val matches = known.filter { row ->
            val rowBook = row.discoveryBook()
            sameReadSeries(rowBook, seed) && (
                seriesReadKey(rowBook) == seriesReadKey(candidate) ||
                    seriesWorkClusters(listOf(candidate, rowBook), seriesName).size == 1
                )
        }
        if (matches.isNotEmpty()) ids += matches.map { it.id }
        else {
            val book = Book(title = candidate.title, author = candidate.author, description = candidate.description,
                coverUrl = candidate.coverUrl, series = candidate.series, sourceId = candidate.sourceId,
                sourceBookId = candidate.id, finished = true, addedAt = READ_STATUS_ADDED_AT, durationMs = candidate.durationMs,
                sizeBytes = candidate.sizeBytes, narrator = candidate.narrator, releaseDate = candidate.releaseDate)
            additions += book
            known += book
        }
    }
    return SeriesReadPlan(ids, additions)
}

/** Single-book read action uses the same work identity as discovery; existing recording data stays intact. */
internal fun planBookRead(existing: List<Book>, candidate: CatalogBook): SeriesReadPlan {
    val matches = existing.filter { catalogWorkKey(it.discoveryBook()) == catalogWorkKey(candidate) }
    if (matches.isNotEmpty()) return SeriesReadPlan(matches.map { it.id }.toSet(), emptyList())
    return SeriesReadPlan(emptySet(), listOf(Book(title = candidate.title, author = candidate.author,
        description = candidate.description, coverUrl = candidate.coverUrl, series = candidate.series,
        sourceId = candidate.sourceId, sourceBookId = candidate.id, finished = true, addedAt = READ_STATUS_ADDED_AT,
        durationMs = candidate.durationMs, sizeBytes = candidate.sizeBytes,
        narrator = candidate.narrator, releaseDate = candidate.releaseDate)))
}

/** Undo contains only read-state provenance, never a replacement library row. */
data class SeriesReadUndo(val before: List<Book>, val added: List<Book>, val completionIds: Map<String, String> = emptyMap(), val finishedAfter: Boolean = true, val removed: List<Book> = emptyList())

internal fun seriesReadUndoFlags(undo: SeriesReadUndo, current: List<Book>): Map<String, Boolean> {
    val prior = undo.before.associateBy { it.id }
    val observed = (undo.before + undo.added).associateBy { it.id }
    return current.mapNotNull { now ->
        val atSave = observed[now.id] ?: return@mapNotNull null
        // A subsequent listen or finish decision belongs to the listener, even on an added row.
        if (now.finished != undo.finishedAfter || now.positionMs != atSave.positionMs || now.trackIndex != atSave.trackIndex ||
            now.lastPlayedAt != atSave.lastPlayedAt) return@mapNotNull null
        now.id to (prior[now.id]?.finished ?: false)
    }.toMap()
}

internal fun seriesReadUndoRemovals(undo: SeriesReadUndo, current: List<Book>): Set<String> {
    val priorIds = undo.before.map { it.id }.toSet()
    val added = undo.added.associateBy { it.id }
    return current.filter { now ->
        val atSave = added[now.id]
        now.id !in priorIds && atSave != null && now.finished == undo.finishedAfter &&
            now.positionMs == atSave.positionMs && now.trackIndex == atSave.trackIndex &&
            now.lastPlayedAt == atSave.lastPlayedAt && now.tracks == atSave.tracks && now.addedAt == atSave.addedAt
    }.map { it.id }.toSet()
}
