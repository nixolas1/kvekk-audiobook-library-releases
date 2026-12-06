package app.mybooks.sources

/** Recommendation-only matching reuses detail matching without changing stored work/recording identity. */
internal class RecommendationOwnership(owned: List<CatalogBook>) {
    private fun normalized(book: CatalogBook) = book.copy(author = seriesAuthorIdentity(book.author).joinToString(", "))
    private val recordings = owned.map { it.sourceId.removeSuffix(".owned") to it.id }.toSet()
    private val byAuthor = owned.map(::normalized).flatMap { book ->
        seriesAuthorIdentity(book.author).map { it to book }
    }.groupBy({ it.first }, { it.second })
    private val matches = java.util.IdentityHashMap<CatalogBook, Boolean>()
    fun contains(book: CatalogBook): Boolean = matches.getOrPut(book) {
        if (book.sourceId == "audible.owned" || (book.sourceId.removeSuffix(".owned") to book.id) in recordings) true
        else {
            val candidate = normalized(book)
            val volume = SearchRanking.seriesPosition(book.series)
            seriesAuthorIdentity(candidate.author).asSequence().flatMap { byAuthor[it].orEmpty().asSequence() }.distinct().any { saved ->
                val savedVolume = SearchRanking.seriesPosition(saved.series)
                (volume == null || savedVolume == null || volume == savedVolume) && sameDetailWork(saved, candidate)
            }
        }
    }
}
