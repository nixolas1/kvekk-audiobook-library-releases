package app.mybooks.sources

import app.mybooks.data.Book
import app.mybooks.data.Follow

/** Evidence for a chip, kept separate from the provider reference used to open it. */
data class ExploreTopic(val label: String, val refs: List<BrowseTopic>, val evidence: String)
data class ExploreEntities(val authors: List<String>, val series: List<String>)

object ExploreSuggestions {
    /** Follow targets have no author constraint here; index their exact matching identities once. */
    private class FollowIndex(follows: List<Follow>) {
        private val targets = discoveryFollows(follows)
        private val authors = targets.filter { it.kind == "author" }.map { discoveryName(it.name) }.toSet()
        private val series = targets.filter { it.kind == "series" }.map { discoveryName(it.name) }.toSet()
        private val authorCache = mutableMapOf<String, Set<String>>()
        private val seriesCache = mutableMapOf<String?, String>()
        fun matches(book: CatalogBook): Boolean =
            authorCache.getOrPut(book.author) { LocalRecommender.authorsOf(book.author).map(::discoveryName).toSet() }.any { it in authors } ||
                seriesCache.getOrPut(book.series) { discoveryName(discoverySeries(book.series).orEmpty()) } in series
    }
    /** Explicit metadata only. Duplicate offers count as one work, and descriptions never invent tags. */
    fun topics(taxonomy: List<BrowseTopic>, saved: List<Book>, follows: List<Follow>, metadata: List<CatalogBook>): List<ExploreTopic> {
        val local = saved.map { catalogWorkKey(it.discoveryBook()) }.toSet()
        val followed = FollowIndex(follows)
        val works = metadata.groupBy(::catalogWorkKey).map { (_, offers) ->
            offers.first().copy(tags = offers.flatMap { it.tags }.distinctBy(::topicKey))
        }
        val personal = works.filter { catalogWorkKey(it) in local || followed.matches(it) }
        val tagCounts = counts(personal)
        val seedTags = tagCounts.keys
        // Relationship means co-occurrence on an observed book, not a lexical guess or a global popularity claim.
        val related = counts(works.filter { b -> b.tags.any { topicKey(it) in seedTags } }).filterKeys { it !in seedTags }
        val grouped = taxonomy.groupBy { topicKey(it.label) }
        val ranked = grouped.map { (key, refs) ->
            // A provider's tag and category are distinct. Prefer an explicit keyword tag when both name the same topic.
            val targets = refs.groupBy { it.sourceId }.values.map { candidates -> candidates.firstOrNull { it.kind == "tag" } ?: candidates.first() }
            val reason = when {
                key in tagCounts -> "From your library and follows"
                key in related -> "Related to your tags"
                refs.any { it.count != null } -> "Popular library subjects"
                else -> "Browse source topics"
            }
            Triple(ExploreTopic(targets.first().label, targets, reason), tagCounts[key] ?: 0, related[key] ?: 0)
        }
        return ranked.sortedWith(compareByDescending<Triple<ExploreTopic, Int, Int>> { it.second > 0 }
            .thenByDescending { it.second }.thenByDescending { it.third }
            .thenByDescending { it.first.refs.mapNotNull(BrowseTopic::count).maxOrNull() ?: -1 }
            .thenBy { topicKey(it.first.label) }).map { it.first }.take(80)
    }
    private fun counts(books: List<CatalogBook>): Map<String, Int> = books.flatMap { b -> b.tags.map(::topicKey).filter(String::isNotBlank).distinct() }.groupingBy { it }.eachCount()

    private val authorSeparators = Regex("""\s*(?:,|&|\band\b|;)\s*""", RegexOption.IGNORE_CASE)
    private fun displayAuthors(value: String) = value.split(authorSeparators).map(String::trim).filter(String::isNotBlank)

    /** Actual library/followed entities first, then entities from catalog books sharing a known tag. */
    fun entities(saved: List<Book>, follows: List<Follow>, metadata: List<CatalogBook>): ExploreEntities {
        val explicit = discoveryFollows(follows)
        val followed = FollowIndex(follows)
        val localAuthors = explicit.filter { it.kind == "author" }.map { it.name } + saved.sortedByDescending { it.lastPlayedAt }.flatMap { displayAuthors(it.author) }
        val localSeries = explicit.filter { it.kind == "series" }.map { it.name } + saved.mapNotNull { discoverySeries(it.series) }
        val localKeys = saved.map { catalogWorkKey(it.discoveryBook()) }.toSet()
        val seedTags = metadata.filter { catalogWorkKey(it) in localKeys || followed.matches(it) }
            .flatMap { it.tags }.map(::topicKey).toSet()
        val related = metadata.distinctBy(::catalogWorkKey).filter { b -> b.tags.any { topicKey(it) in seedTags } }
        fun clean(names: List<String>) = names.map(String::trim).filter { it.isNotBlank() && !it.equals("unknown author", true) }.distinctBy(::discoveryName).take(24)
        return ExploreEntities(clean(localAuthors + related.flatMap { displayAuthors(it.author) }),
            clean(localSeries + related.mapNotNull { discoverySeries(it.series) }))
    }
}
