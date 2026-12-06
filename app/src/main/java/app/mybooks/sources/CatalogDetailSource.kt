package app.mybooks.sources

/** Optional exact-recording public detail enrichment; it never establishes account entitlement. */
interface CatalogDetailSource {
    suspend fun detail(book: CatalogBook): CatalogBook
}
