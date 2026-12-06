package app.mybooks.sources

/** Small synchronous facade for native callers; the Android app uses these same rules directly. */
class CatalogRules {
    fun sameDetailWork(seed: CatalogBook, candidate: CatalogBook): Boolean = app.mybooks.sources.sameDetailWork(seed, candidate)
    fun detailSearchTitle(book: CatalogBook): String = app.mybooks.sources.detailSearchTitle(book)
    fun normalize(text: String): String = SearchRanking.normalize(text)
    fun workKey(book: CatalogBook): String = catalogWorkKey(book)
    fun workKey(sourceID: String, bookID: String, title: String, author: String): String =
        catalogWorkKey(CatalogBook(sourceID, bookID, title, author))
    fun score(query: String, title: String, author: String, series: String?): Int =
        SearchRanking.score(query, CatalogBook("", "", title, author, series = series))
    fun score(query: String, book: CatalogBook): Int = SearchRanking.score(query, book)
    fun rank(query: String, books: List<CatalogBook>): List<CatalogBook> = SearchRanking.rank(query, books)
}
