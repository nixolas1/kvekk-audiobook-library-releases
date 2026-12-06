package app.mybooks.sources

/** An opaque provider identifier; labels alone never become guessed tag URLs or subject IDs. */
data class BrowseTopicsBatch(val topics: List<BrowseTopic>, val failures: Map<String, String>)

data class BrowseTopic(val sourceId: String, val id: String, val label: String, val count: Int? = null, val kind: String = "tag")

/** A source that can search. Implementations return catalog data only, never audio bytes. */
interface CatalogSource {
    val info: SourceInfo
    val permissions: SourcePermissions
    suspend fun search(query: String): List<CatalogBook>

    /** Provider taxonomy. Empty means this source does not offer real topic browsing. */
    suspend fun topics(): List<BrowseTopic> = emptyList()
    suspend fun browseTopic(topic: BrowseTopic): List<CatalogBook> = throw SourceException.Unsupported(info.id, "topic browsing")
    /** Resolve a label only against the provider's observed taxonomy; never silently search prose. */
    suspend fun browse(topic: String): List<CatalogBook> {
        val ref = topics().firstOrNull { topicKey(it.label) == topicKey(topic) }
            ?: throw SourceException.Unsupported(info.id, "this topic")
        return browseTopic(ref)
    }
}

internal const val MAX_QUERY_CHARS = 200
internal const val MAX_RESULTS = 50

internal fun normalizeQuery(query: String): String {
    val q = query.trim().replace(Regex("\\s+"), " ")
    if (q.isEmpty()) throw SourceException.InvalidQuery("Enter a title to search for")
    if (q.length > MAX_QUERY_CHARS) throw SourceException.InvalidQuery("Search text is too long (max $MAX_QUERY_CHARS characters)")
    if (q.any { it.isISOControl() }) throw SourceException.InvalidQuery("Search text contains control characters")
    return q
}

private const val MAX_QUERY_VARIANTS = 3
private const val STRONG_MATCH = 500

/**
 * Runs [fetch] for the original query, then for simplified variants (see [SearchRanking.queryVariants]) only
 * until some result is a strong title/series match. Sequential and capped, so provider load stays bounded.
 * Failures: the first variant's error surfaces when nothing was found; later failures never discard results.
 */
internal suspend fun searchWithVariants(query: String, fetch: suspend (String) -> List<CatalogBook>): List<CatalogBook> {
    val found = ArrayList<CatalogBook>()
    var firstProblem: SourceException? = null
    for (variant in SearchRanking.queryVariants(query).take(MAX_QUERY_VARIANTS)) {
        try {
            found += fetch(variant)
        } catch (e: SourceException) {
            if (firstProblem == null) firstProblem = e
            if (e !is SourceException.SourceChanged) break
        }
        if (found.any { SearchRanking.score(query, it) >= STRONG_MATCH }) break
    }
    if (found.isEmpty() && firstProblem != null) throw firstProblem
    return SearchRanking.rank(query, found).take(MAX_RESULTS)
}

internal fun topicKey(label: String) = SearchRanking.normalize(label).let { if (it in setOf("sci fi", "scifi")) "science fiction" else it }
