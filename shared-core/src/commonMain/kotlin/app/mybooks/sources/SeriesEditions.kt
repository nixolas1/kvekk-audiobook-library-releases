package app.mybooks.sources

/** Presentation grouping only: each edition retains its own recording facts. */
data class SeriesEditionGroup(val key: String, val position: Double?, val editions: List<CatalogBook>) {
    val preferred: CatalogBook get() = editions.first()
}

/** Known positions stay in reading order across languages; unknown positions remain distinct. */
fun groupSeriesEditions(books: List<CatalogBook>): List<SeriesEditionGroup> {
    fun key(book: CatalogBook): String {
        val position = SearchRanking.seriesPosition(book.series)
        return if (position != null) "${SearchRanking.normalize(SearchRanking.seriesName(book.series.orEmpty()))}:$position"
        else "unpositioned:${catalogWorkKey(book)}"
    }
    fun completeness(book: CatalogBook) = listOf(book.author.takeUnless { it.isBlank() || it.equals("Unknown author", true) },
        book.narrator, book.description.takeIf { it.isNotBlank() }, book.language, book.releaseDate,
        book.durationMs.takeIf { it > 0 }, book.sizeBytes.takeIf { it > 0 }).count { it != null }
    return books.distinctBy { it.sourceId to it.id }.groupBy(::key).map { (key, editions) ->
        SeriesEditionGroup(key, SearchRanking.seriesPosition(editions.first().series), editions.sortedWith(
            compareByDescending<CatalogBook> { !it.coverUrl.isNullOrBlank() }
                .thenByDescending(::completeness).thenByDescending { it.releaseDate.orEmpty() }
                .thenBy { it.sourceId }.thenBy { it.id }))
    }.sortedWith(compareBy<SeriesEditionGroup> { it.position == null }.thenBy { it.position ?: Double.MAX_VALUE }.thenBy { it.preferred.title })
}
