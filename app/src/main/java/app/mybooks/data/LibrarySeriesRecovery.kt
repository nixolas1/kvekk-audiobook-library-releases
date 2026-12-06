package app.mybooks.data

import app.mybooks.sources.LocalRecommender
import app.mybooks.sources.SearchRanking
import app.mybooks.sources.discoverySeries

/** Restore may fill an omitted field only for the exact record selected by the restore matcher. */
internal fun backupSeriesRepair(local: Book, incoming: Book): String? {
    val sameIdentity = local.id == incoming.id ||
        (!local.sourceId.isNullOrBlank() && !local.sourceBookId.isNullOrBlank() &&
            local.sourceId == incoming.sourceId && local.sourceBookId == incoming.sourceBookId)
    return incoming.series?.takeIf { sameIdentity && local.series.isNullOrBlank() && it.isNotBlank() }
}

private val singleSeriesNumber = Regex("""^.+?\s*(?:#|,?\s+(?:book|volume|vol\.?)\s+)\d+$""", RegexOption.IGNORE_CASE)
private val numberedPrefix = Regex("""^(?:book|volume|vol)\s+(\d+)\s+(.+)$""")
private val numberedSuffix = Regex("""^(.+?)\s+(?:book|volume|vol)\s+(\d+)$""")

/** Display-only recovery from an explicit title and a matching numbered recording already in the library.
 * No network guesses or stored mutations: unknown, conflicting and differently authored works stay unknown.
 */
internal fun resolveLibrarySeries(books: List<Book>): List<Book> {
    data class Evidence(val author: Set<String>, val name: String, val position: Double, val series: String)
    val evidence = books.mapNotNull { book ->
        val series = book.series?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        if (!singleSeriesNumber.matches(series.trim())) return@mapNotNull null
        val name = discoverySeries(series)?.let(SearchRanking::normalize) ?: return@mapNotNull null
        val position = SearchRanking.seriesPosition(series) ?: return@mapNotNull null
        Evidence(LocalRecommender.authorsOf(book.author), name, position, series)
    }
    return books.map { book ->
        if (!book.series.isNullOrBlank()) return@map book
        val title = SearchRanking.normalize(book.title)
        val prefix = numberedPrefix.matchEntire(title)
        val suffix = numberedSuffix.matchEntire(title)
        val name = prefix?.groupValues?.get(2) ?: suffix?.groupValues?.get(1) ?: return@map book
        val position = (prefix?.groupValues?.get(1) ?: suffix?.groupValues?.get(2))?.toDoubleOrNull() ?: return@map book
        val authors = LocalRecommender.authorsOf(book.author)
        if (authors.isEmpty() || "unknown author" in authors) return@map book
        val matches = evidence.filter { it.author == authors && it.name == name && it.position == position }
        val identities = matches.map { SearchRanking.normalize(it.series) }.distinct()
        if (identities.size == 1) book.copy(series = matches.first().series) else book
    }
}
