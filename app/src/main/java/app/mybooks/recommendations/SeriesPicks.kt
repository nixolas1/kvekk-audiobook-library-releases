package app.mybooks.recommendations

import app.mybooks.data.Book
import app.mybooks.sources.LocalRecommender
import app.mybooks.sources.PersonalDiscovery
import app.mybooks.sources.discoveryName
import app.mybooks.sources.discoverySeries
import kotlinx.serialization.Serializable
import kotlin.math.ln
import kotlin.math.sqrt

@Serializable data class SeriesCatalog(
    val builtAt: String, val upstreamVersion: String,
    val works: List<RankableSeries>, val lists: List<Map<String, Int>>,
)

/** Series metadata is deliberately separate from catalog recordings and acquisition offers. */
@Serializable data class RankableSeries(
    val id: String, val title: String, val authors: List<String>,
    val asins: Set<String> = emptySet(), val tags: Set<String> = emptySet(),
    val core: Boolean = true, val quality: Double? = null, val status: String = "unknown",
)

data class SeriesPick(val series: RankableSeries, val score: Double, val reasons: List<String>)

/** Local adaptation of Loot Table's MIT-licensed scoring. See assets/series-picks/LICENSE.txt. */
class SeriesPicks(val catalog: SeriesCatalog) {
    val works = catalog.works.associateBy { it.id }
    val appearances = catalog.lists.flatMap { it.keys }.groupingBy { it }.eachCount()
    val community = catalog.works.filter { it.quality != null }
        .sortedWith(compareByDescending<RankableSeries> { it.quality }.thenBy { it.id })
    private val communityPosition = community.mapIndexed { i, w -> w.id to i + 1 }.toMap()
    private val tagged = catalog.works.filter { it.tags.isNotEmpty() }
    private val idf = tagged.flatMap { it.tags }.groupingBy { it }.eachCount()
        .mapValues { (_, n) -> ln(tagged.size.toDouble() / n) + 0.5 }
    private val idfSquared = idf.mapValues { (_, v) -> v * v }
    private val norms = tagged.associate { w -> w.id to sqrt(w.tags.sumOf { idfSquared.getValue(it) }) }
    private val byAsin = catalog.works.flatMap { w -> w.asins.map { it to w } }.groupBy({ it.first }, { it.second })
    private val byName = catalog.works.groupBy { discoveryName(it.title) }

    /** Occupied tiers of each list, compacted to 0-based positions: imported lists can skip numbers and tie. */
    private val tierPositions: List<Map<Int, Int>> = catalog.lists.map { list ->
        list.values.distinct().sorted().withIndex().associate { it.value to it.index }
    }

    private class BrowseEntry(val pick: SeriesPick, val haystack: String)

    /** Popularity descending, then title; the sort is stable so catalog order breaks remaining ties. */
    private val browseEntries: List<BrowseEntry> by lazy {
        catalog.works.sortedWith(compareByDescending<RankableSeries> { appearances[it.id] ?: 0 }.thenBy { it.title })
            .map { BrowseEntry(SeriesPick(it, 0.0, emptyList()), discoveryName(it.title + " " + it.authors.joinToString(" "))) }
    }

    val communityRows: List<SeriesPick> by lazy {
        community.take(100).mapIndexed { i, w -> SeriesPick(w, 0.0, listOf("#${i + 1} in the community snapshot")) }
    }

    /** Rank-series rows. [libraryIds] limits to those series; [myTiers] keeps only ranked series, best tier first. */
    fun browse(ranks: Map<String, Int>, query: String = "", libraryIds: Set<String>? = null, myTiers: Boolean = false): List<SeriesPick> {
        val needle = if (query.isBlank()) null else discoveryName(query)
        if (needle == null && libraryIds == null && !myTiers) return browseEntries.map { it.pick }
        val rows = ArrayList<SeriesPick>()
        for (e in browseEntries) {
            val id = e.pick.series.id
            if ((libraryIds == null || id in libraryIds) && (!myTiers || id in ranks) && (needle == null || e.haystack.contains(needle))) rows.add(e.pick)
        }
        if (myTiers) rows.sortBy { ranks[it.series.id] ?: 6 }
        return rows
    }

    fun similarity(a: RankableSeries, b: RankableSeries): Double {
        val norm = (norms[a.id] ?: return 0.0) * (norms[b.id] ?: return 0.0)
        if (norm == 0.0) return 0.0
        var shared = 0.0
        for (tag in a.tags) if (tag in b.tags) shared += idfSquared.getValue(tag)
        return shared / norm
    }

    /** Match exact provider IDs, or series AND author. Ambiguous names never merge library identity. */
    fun match(book: Book): RankableSeries? {
        if (book.sourceId in setOf("audible", "audible.owned")) {
            byAsin[book.sourceBookId]?.distinctBy { it.id }?.singleOrNull()?.let { return it }
        }
        val name = discoverySeries(book.series) ?: return null
        val authors = LocalRecommender.authorsOf(book.author).map(::discoveryName).toSet()
        return byName[discoveryName(name)].orEmpty().filter { w -> w.authors.any { discoveryName(it) in authors } }.singleOrNull()
    }

    fun library(saved: List<Book>): Map<String, List<Book>> = saved.mapNotNull { b -> match(b)?.let { it.id to b } }
        .groupBy({ it.first }, { it.second })

    fun neighbourWeights(ranks: Map<String, Int>): Map<Int, Double> = buildMap {
        catalog.lists.forEachIndexed { index, list ->
            val shared = list.keys.filter { ranks[it] in 0..5 }
            var agree = 0; var disagree = 0
            for (a in shared.indices) for (b in a + 1 until shared.size) {
                val mine = ranks.getValue(shared[a]) - ranks.getValue(shared[b])
                val theirs = list.getValue(shared[a]) - list.getValue(shared[b])
                if (mine != 0 && theirs != 0) { if ((mine > 0) == (theirs > 0)) agree++ else disagree++ }
            }
            val n = agree + disagree
            if (n >= 3 && agree > disagree) put(index, (agree - disagree).toDouble() / (n + 10))
        }
    }

    fun recommend(ranks: Map<String, Int>, saved: List<Book> = emptyList()): List<SeriesPick> =
        recommendExcluding(ranks, saved.filter(PersonalDiscovery::hasListened).mapNotNull(::match).map { it.id }.toSet())

    /** Same as [recommend] with the matched series IDs of started or finished books already resolved. */
    fun recommendExcluding(ranks: Map<String, Int>, listened: Set<String>): List<SeriesPick> {
        val valid = ranks.filter { (id, tier) -> id in works && tier in 0..5 }
        val neighbours = neighbourWeights(valid)
        val numerator = mutableMapOf<String, Double>(); val denominator = mutableMapOf<String, Double>()
        val support = mutableMapOf<String, Int>()
        neighbours.forEach { (i, weight) ->
            val list = catalog.lists[i]
            // Compact occupied tiers: imported lists can have skipped numbers and ties.
            val positions = tierPositions[i]
            if (positions.size > 1) list.forEach { (id, rank) ->
                val position = 1.0 - positions.getValue(rank).toDouble() / (positions.size - 1)
                numerator[id] = (numerator[id] ?: 0.0) + weight * position
                denominator[id] = (denominator[id] ?: 0.0) + weight
                support[id] = (support[id] ?: 0) + 1
            }
        }
        val likedSeeds = valid.filterValues { it <= 2 }.map { (id, _) -> works.getValue(id) }
        val likedWeights = valid.filterValues { it <= 2 }.map { (_, tier) -> LIKED_WEIGHTS[tier] }
        val disliked = valid.filterValues { it >= 4 }.map { (id, tier) -> works.getValue(id) to if (tier == 5) 1.0 else .5 }
        val favouriteAuthors = valid.filterValues { it <= 1 }.keys.flatMap { works.getValue(it).authors }.toSet()
        val maxLists = (appearances.values.maxOrNull() ?: 1).coerceAtLeast(1)
        return catalog.works.asSequence().filter { it.core && it.id !in valid && it.id !in listened }.mapNotNull { w ->
            if (w.quality == null && w.tags.isEmpty() && w.authors.none { it in favouriteAuthors } && w.id !in support) return@mapNotNull null
            var bestSeed: RankableSeries? = null; var bestValue = 0.0
            for (k in likedSeeds.indices) {
                val v = likedWeights[k] * similarity(w, likedSeeds[k])
                if (bestSeed == null || v > bestValue) { bestSeed = likedSeeds[k]; bestValue = v }
            }
            val negative = disliked.maxOfOrNull { (seed, weight) -> weight * similarity(w, seed) } ?: 0.0
            val sameAuthor = w.authors.firstOrNull { it in favouriteAuthors }
            val neighbour = numerator[w.id]?.let { (it + .25) / (denominator.getValue(w.id) + .5) } ?: .5
            val content = (if (bestSeed != null) bestValue else 0.0) - .5 * negative
            val score = .5 * (w.quality ?: 0.0) + 2.0 * (neighbour - .5) + 2.0 * content +
                (if (sameAuthor != null) .5 else 0.0) + 1.5 * ln(1.0 + (appearances[w.id] ?: 0)) / ln(1.0 + maxLists)
            val reasons = buildList {
                if (bestSeed != null && bestValue >= .35) {
                    val tags = w.tags.intersect(bestSeed.tags).sortedByDescending { idf[it] }.take(3).map { it.substringAfter(':') }
                    add("Like ${bestSeed.title}: ${tags.joinToString(", ")}")
                }
                support[w.id]?.let { add("$it community ${if (it == 1) "list agrees" else "lists agree"} with your ranking and includes this series") }
                sameAuthor?.let { add("$it also wrote one of your S or A picks") }
                communityPosition[w.id]?.let { add("#$it of ${community.size} in the community snapshot") }
                if (isEmpty()) add("Story tags and community popularity; rank more series to refine your picks")
            }
            SeriesPick(w, score, reasons)
        }.sortedWith(compareByDescending<SeriesPick> { it.score }.thenBy { it.series.id }).toList()
    }
}

private val LIKED_WEIGHTS = doubleArrayOf(1.0, .8, .4)

val SERIES_TIERS = listOf("S", "A", "B", "C", "D", "F")
