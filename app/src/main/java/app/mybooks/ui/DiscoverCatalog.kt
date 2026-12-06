package app.mybooks.ui

import app.mybooks.data.hasAudio

import app.mybooks.data.Book
import app.mybooks.sources.*

internal enum class DiscoverSort(val label: String) { BEST("Best match"), TITLE("Title"), SERIES("Series order") }

/** Only preformatted, stable values enter a scrolling row. Offers stay in the detail lookup. */
internal data class DiscoverRow(
    val key: String,
    val title: String,
    val author: String,
    val cover: String?,
    val sources: String,
    val meta: String,
    val seriesName: String?,
    val seriesPosition: Double?,
    val score: Int,
    val releaseDate: String? = null,
    val seriesLabel: String? = null,
) {
    val titleOrder = title.lowercase()
    val seriesOrder = seriesName?.lowercase().orEmpty()
}

internal class DiscoverCatalog(
    val groups: Map<String, CatalogGroup> = emptyMap(),
    val rows: List<DiscoverRow> = emptyList(),
    val matchingSeries: List<String> = emptyList(),
    val hasSeries: Boolean = false,
) {
    fun orderedRows(sort: DiscoverSort, searching: Boolean, seriesOnly: Boolean): List<DiscoverRow> {
        val filtered = if (seriesOnly) rows.filter { it.seriesName in matchingSeries } else rows
        return when (if (seriesOnly) DiscoverSort.SERIES else sort) {
            DiscoverSort.BEST -> if (searching) filtered.sortedByDescending { it.score } else filtered
            DiscoverSort.TITLE -> filtered.sortedBy { it.titleOrder }
            DiscoverSort.SERIES -> filtered.sortedWith(compareBy(
                { it.seriesName == null }, { it.seriesOrder }, { it.seriesPosition ?: Double.MAX_VALUE }, { it.titleOrder },
            ))
        }
    }
}

internal fun CatalogGroup.series() = book.series ?: offers.firstNotNullOfOrNull { it.series }
private fun seriesName(series: String?) = series?.substringBeforeLast(" #")?.trim()?.takeIf { it.isNotEmpty() }
private fun seriesPosition(series: String?) = series?.takeIf { " #" in it }?.substringAfterLast(" #")?.trim()?.toDoubleOrNull()
private fun normalizedSeries(value: String) = SearchRanking.withoutLeadingArticle(SearchRanking.normalize(value))

/** Call on a worker dispatcher when a catalog batch changes, never from a lazy item. */
internal fun prepareDiscoverCatalog(
    books: List<CatalogBook>, sources: List<SourceInfo>, term: String, searching: Boolean,
    canResolve: (CatalogBook) -> Boolean,
): DiscoverCatalog {
    val groups = linkedMapOf<String, CatalogGroup>()
    val rows = groupCatalog(books).mapNotNull { group ->
        val listed = group.offers.filter { !isMetadataOnly(it.sourceId) && canResolve(it) }
        if (listed.isEmpty()) return@mapNotNull null
        groups[group.key] = group
        val book = group.book
        val series = group.series()
        val names = listed.map { sourceLabel(sources, it.sourceId) }.distinct()
        val meta = joinMeta(listed.firstNotNullOfOrNull { formatLength(it.durationMs) } ?: formatLength(book.durationMs),
            listed.firstNotNullOfOrNull { formatBytes(it.sizeBytes) }, listed.mapNotNull { it.priceLabel }.distinct().singleOrNull())
        DiscoverRow(group.key, book.title, book.author, book.coverUrl, names.joinToString(" · "), meta,
            seriesName(series), seriesPosition(series),
            if (searching) group.offers.maxOf { SearchRanking.score(term, it) } else 0,
            book.releaseDate ?: listed.firstNotNullOfOrNull { it.releaseDate }, series?.takeIf(String::isNotBlank))
    }
    val normalizedTerm = normalizedSeries(term)
    return DiscoverCatalog(groups, rows,
        rows.mapNotNull { it.seriesName }.distinct().filter { normalizedSeries(it) == normalizedTerm },
        groups.values.any { it.series() != null })
}

/** Normalize a local book once per library update, then use O(1) membership checks while scrolling. */
internal fun discoverLocalWorkKeys(saved: List<Book>): Set<String> =
    saved.asSequence().filter { it.hasAudio }.map { it.workKey() }.toHashSet()
