package app.mybooks.companion

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.MetadataText
import app.mybooks.sources.SearchRanking
import app.mybooks.sources.detailAbbAlternateQuery
import app.mybooks.sources.detailSearchTitle
import app.mybooks.sources.sameDetailWork

/** Normalize the provider's displayed series/volume without changing the edition title. */
internal fun companionSeries(display: String): String {
    val text = MetadataText.line(display, MetadataText.MAX_SERIES)
    val digits = text.takeLastWhile { it in '0'..'9' }
    val number = digits.toIntOrNull() ?: return text
    val prefix = text.dropLast(digits.length)
    val label = prefix.trimEnd()
    val marker = listOf("Book", "Volume", "Vol.", "Vol", "№", "#").firstOrNull {
        label.endsWith(it, ignoreCase = true) && (it == "#" || it == "№" || label.getOrNull(label.length - it.length - 1) in listOf(' ', ','))
    }
    val name = when {
        marker != null -> label.dropLast(marker.length).trimEnd().removeSuffix(",").trimEnd()
        prefix.endsWith(' ') -> label
        else -> return text
    }
    if (name.isEmpty()) return text
    return "$name #$number".takeIf { it.length <= MetadataText.MAX_SERIES } ?: text
}

internal fun companionSearchBook(title: String, author: String): CatalogBook {
    val clean = SearchRanking.stripAnnotations(title)
    val labelled = Regex("^(.+?)\\s+(?:Book|Volume|Vol\\.?)\\s+(\\d+)\\s*(?::|[-–—])\\s*(.+)$", RegexOption.IGNORE_CASE).matchEntire(clean)
    val series = labelled?.let { "${it.groupValues[1].trim()} #${(it.groupValues[2].toIntOrNull() ?: return CatalogBook("companion", "query", clean, author))}" }
    return CatalogBook("companion", "query", clean, author, series = series)
}

/** Reuse the catalog/ABB work-title and numbered-series recovery rules. */
internal fun companionSearchQueries(title: String, author: String): List<String> {
    val book = companionSearchBook(title, author)
    val primary = detailSearchTitle(book)
    val series = SearchRanking.seriesName(book.series)
    return (listOf(primary) + listOfNotNull(detailAbbAlternateQuery(book)) +
        SearchRanking.queryVariants(primary) + listOfNotNull(series.takeIf { it.isNotBlank() }?.let { "$it $author" }))
        .filter { it.isNotBlank() }.distinct().take(5)
}

internal fun companionWorkCompatible(title: String, author: String, result: LibGenResult): Boolean {
    val requested = companionSearchBook(title, author)
    val volume = SearchRanking.seriesPosition(requested.series)
    if (volume != null) return companionSameWork(title, author, result)
    return CompanionRanking.titleCompatible(title, result.title) || companionSameWork(title, author, result)
}

internal fun companionSameWork(title: String, author: String, result: LibGenResult): Boolean {
    val requested = companionSearchBook(title, author)
    var offered = CatalogBook("companion", result.md5, result.title, result.author, series = result.series.takeIf { it.isNotBlank() })
    // Providers commonly omit #1 on a first-volume title, but later volumes need explicit evidence.
    val requestedSeries = SearchRanking.seriesName(requested.series)
    if (SearchRanking.seriesPosition(requested.series) == 1.0 && SearchRanking.seriesPosition(offered.series) == null &&
        !Regex("\\d|(?i)\\bbooks?\\b").containsMatchIn(result.title) &&
        (SearchRanking.normalize(result.series) == SearchRanking.normalize(requestedSeries) ||
            SearchRanking.normalize(result.title.substringBefore(':')) == SearchRanking.normalize(requestedSeries))) {
        offered = offered.copy(series = requested.series)
    }
    if (sameDetailWork(requested, offered)) return true
    // A small spelling variation is allowed only with independently matching series, volume and author.
    val series = requested.series ?: return false
    if (SearchRanking.normalize(SearchRanking.seriesName(series)) != SearchRanking.normalize(SearchRanking.seriesName(offered.series)) ||
        SearchRanking.seriesPosition(series) == null || SearchRanking.seriesPosition(series) != SearchRanking.seriesPosition(offered.series) ||
        !CompanionRanking.authorCompatible(author, result.author)) return false
    val left = SearchRanking.normalize(detailSearchTitle(requested)).split(' ').filter { it.isNotBlank() }
    val right = SearchRanking.normalize(detailSearchTitle(offered)).split(' ').filter { it.isNotBlank() }
    if (left.size != right.size) return false
    val differences = left.zip(right).filter { it.first != it.second }
    return differences.size == 1 && differences.single().let { (a, b) ->
        minOf(a.length, b.length) >= 7 && editDistance(a, b) <= 2
    }
}

private fun editDistance(a: String, b: String): Int {
    var row = IntArray(b.length + 1) { it }
    for (i in a.indices) {
        val next = IntArray(b.length + 1); next[0] = i + 1
        for (j in b.indices) next[j + 1] = minOf(next[j] + 1, row[j + 1] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
        row = next
    }
    return row.last()
}
