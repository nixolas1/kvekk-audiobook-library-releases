package app.mybooks.sources

import app.mybooks.data.Book
import app.mybooks.data.Follow
import app.mybooks.data.LitRpgPickContext
import app.mybooks.data.litRpgFeedPicks
import app.mybooks.data.matchedLitRpgSeries
import kotlin.math.ln

/** Distance changes the balance of evidence, never the listener's saved preferences. */
enum class ExploreDistance { Close, StepOut, Far }

object ExploreDialRanking {
    private val word = Regex("[\\p{L}]{4,}")
    private val bridges = linkedMapOf(
        "wit" to setOf("wit", "witty", "humor", "humour", "comic", "comedy", "funny"),
        "satire" to setOf("satire", "satirical", "absurd", "absurdist"),
        "myth" to setOf("myth", "myths", "mythology", "folklore", "legend", "fable"),
        "narrative voice" to setOf("lyrical", "narrator", "storytelling", "voice", "poetic"),
    )
    private fun terms(book: CatalogBook) = word.findAll(SearchRanking.normalize(book.description + " " + book.tags.joinToString(" "))).map { it.value }.toSet()
    private fun affinities(book: CatalogBook): Set<String> {
        val words = terms(book)
        return bridges.filterValues { words.intersect(it).isNotEmpty() }.keys
    }
    private fun genres(book: CatalogBook) = PersonalDiscovery.topics(listOf(book)).toSet() + book.tags.map { it.trim() }.filter { it.isNotEmpty() }

    /** Conservative confidence: a small perfect sample cannot outrank a large, strong sample. */
    internal fun quality(book: CatalogBook): Pair<Double, String>? {
        fun evidence(rating: Double?, count: Int?, source: String): Pair<Double, String>? {
            if (rating == null || rating !in 0.0..5.0 || count == null || count <= 0) return null
            val adjusted = (rating * count + 3.5 * 100) / (count + 100)
            return adjusted / 5.0 * (ln(1.0 + count) / ln(10001.0)).coerceAtMost(1.0) to source
        }
        return listOfNotNull(evidence(book.goodreadsRating, book.goodreadsRatingCount, "Goodreads"),
            evidence(book.audibleRating, book.audibleRatingCount, "Audible")).maxByOrNull { it.first }
    }

    /** Reorder within each six-book page; repeated writers remain available on later pages. */
    internal fun diversePages(ranked: List<PersonalPick>, pageSize: Int = 6): List<PersonalPick> {
        // Cache normalized names before the greedy scan, including writers deferred to later pages.
        data class Entry(val pick: PersonalPick, val authors: Set<String>, val series: String?)
        val authorCache = mutableMapOf<String, Set<String>>()
        val seriesCache = mutableMapOf<String?, String?>()
        val remaining = ranked.map { pick ->
            val book = pick.group.book
            Entry(pick, authorCache.getOrPut(book.author) {
                LocalRecommender.authorsOf(book.author).map(::discoveryName)
                    .filter { it.isNotBlank() && it != "unknown author" }.toSet()
            }, seriesCache.getOrPut(book.series) { discoverySeries(book.series)?.let(::discoveryName) })
        }.toMutableList()
        val result = mutableListOf<PersonalPick>()
        while (remaining.isNotEmpty()) {
            val authors = mutableSetOf<String>()
            val series = mutableSetOf<String>()
            repeat(minOf(pageSize, remaining.size)) {
                val index = remaining.indexOfFirst { entry ->
                    entry.authors.none { it in authors } && entry.series?.let { it !in series } != false
                }.takeIf { it >= 0 } ?: 0
                val entry = remaining.removeAt(index)
                result += entry.pick
                authors += entry.authors
                entry.series?.let { series += it }
            }
        }
        return result
    }

    fun rank(candidates: List<CatalogBook>, saved: List<Book>, follows: List<Follow>, taste: List<Taste>,
             interested: List<CatalogBook> = emptyList(), distance: ExploreDistance = ExploreDistance.Close,
             freshGenre: String? = null, litRpg: LitRpgPickContext? = null, trustedGenreResults: Boolean = false): List<PersonalPick> {
        val workKeys = java.util.IdentityHashMap<CatalogBook, String>()
        fun workKey(book: CatalogBook) = workKeys.getOrPut(book) { catalogWorkKey(book) }
        val savedCatalog = saved.map { it.discoveryBook() }
        val rejected = taste.filter { it.verdict != "liked" }.map { workKey(it.book) }.toSet()
        val excluded = rejected + savedCatalog.map(::workKey) + interested.map(::workKey)
        val ownership = RecommendationOwnership(savedCatalog)
        val groups = groupCatalog(candidates).filter { workKey(it.book) !in excluded && it.offers.none(ownership::contains) }
        val normalizedNames = mutableMapOf<String, String>()
        fun name(value: String) = normalizedNames.getOrPut(value) { discoveryName(value) }
        val genre = freshGenre?.let(::name)
        if (freshGenre != null) return groups.filter { b ->
            trustedGenreResults || genres(b.book).any { name(it) == genre } || b.book.tags.any { name(it) == genre }
        }.map { g ->
            val quality = quality(g.book)
            PersonalPick(g, quality?.let { "$freshGenre · supported by ${it.second} ratings" } ?: "$freshGenre · ratings unavailable", quality?.first ?: 0.0)
        }.sortedWith(compareByDescending<PersonalPick> { it.score }.thenBy { it.group.key }).let { diversePages(it) }

        val positive = taste.filter { it.verdict == "liked" }.map { it.book }
        val personal = PersonalDiscovery.rank(candidates, saved, follows, taste + interested.map { Taste(it, "liked") }).associateBy { workKey(it.group.book) }
        val tierPicks = litRpg?.let { litRpgFeedPicks(it, positive).associateBy { pick -> pick.series.id } }.orEmpty()
        fun match(group: CatalogGroup): PersonalPick? = personal[workKey(group.book)] ?: litRpg?.let {
            matchedLitRpgSeries(it.index, group.book)
        }?.let { tierPicks[it] }?.let { PersonalPick(group, "From your LitRPG series preferences", it.score) }
        val seeds = (positive + interested + saved.zip(savedCatalog).filter { PersonalDiscovery.hasListened(it.first) }.map { it.second } + savedCatalog).distinctBy(::workKey)
            .filterNot { workKey(it) in rejected }
        val seedAffinities = seeds.associateWith(::affinities)
        // Retain the earliest seed and its bridge order, exactly as the former nested scan did.
        val firstAffinitySeeds = mutableMapOf<String, Pair<Int, CatalogBook>>()
        seeds.forEachIndexed { index, seed ->
            seedAffinities.getValue(seed).forEach { firstAffinitySeeds.putIfAbsent(it, index to seed) }
        }
        val authorCache = mutableMapOf<String, Set<String>>()
        fun authors(value: String) = authorCache.getOrPut(value) { LocalRecommender.authorsOf(value) }
        val seedGenres = seeds.associateWith(::genres)
        val dominant = seeds.flatMap { seedGenres[it].orEmpty() }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        val familiarAuthors = seeds.flatMap { authors(it.author) }.toSet() + follows.filter { it.kind == "author" }.flatMap { authors(it.name) }
        val familiarSeries = (seeds.mapNotNull { discoverySeries(it.series) } + follows.filter { it.kind == "series" }.map { it.name }).map(::discoveryName).toSet()
        val hasSignals = seeds.isNotEmpty() || follows.isNotEmpty()
        return groups.mapNotNull { g ->
            val book = g.book
            val match = match(g)
            val candidateAffinities = affinities(book)
            val candidateGenres = genres(book)
            val affinity = candidateAffinities.mapNotNull { firstAffinitySeeds[it] }.minByOrNull { it.first }?.let { (_, seed) ->
                seed to seedAffinities.getValue(seed).first { it in candidateAffinities }
            }
            val familiar = authors(book.author).any { it in familiarAuthors } || discoverySeries(book.series)?.let(::discoveryName) in familiarSeries
            val detour = !familiar && seeds.isNotEmpty() && (dominant == null || dominant !in candidateGenres)
            val quality = quality(book)
            // Each supported work belongs to one distance. Newness changes the pool, not just its sort.
            val lane = when {
                !hasSignals || familiar -> ExploreDistance.Close
                detour && quality != null && quality.first >= .45 && (affinity != null || match != null) -> ExploreDistance.Far
                affinity != null || match != null -> ExploreDistance.StepOut
                else -> null
            }
            if (lane != distance) return@mapNotNull null
            when (lane) {
                ExploreDistance.Close -> match ?: PersonalPick(g, quality?.let { "Supported by ${it.second} ratings" } ?: if (hasSignals) "A familiar writer or series" else "", quality?.first ?: 0.0)
                ExploreDistance.StepOut -> affinity?.let { PersonalPick(g, "Shares ${it.second} with ${it.first.title}", 3.0 + (quality?.first ?: 0.0) + (match?.score ?: 0.0) * .15) }
                    ?: match!!.copy(score = match.score * .5)
                ExploreDistance.Far -> PersonalPick(g, affinity?.let { "${it.second.replaceFirstChar { ch -> ch.uppercase() }} like ${it.first.title} · supported by ${quality!!.second} ratings" }
                    ?: "${match!!.reason} · a different writer supported by ${quality!!.second} ratings", quality!!.first * 10)
                null -> null
            }
        }.sortedWith(compareByDescending<PersonalPick> { it.score }.thenBy { it.group.key }).let { diversePages(it) }
    }
}

/** Preserve displayed picks while unseen picks rerank; excluded picks are hidden and return to their place when the exclusion lifts. */
class ExploreDialSession {
    private var displayed = emptyList<PersonalPick>()
    fun reset() { displayed = emptyList() }
    fun visible(
        ranked: List<PersonalPick>, excluded: Set<String> = emptySet(), limit: Int = 6,
        hidden: (PersonalPick) -> Boolean = { false },
        requireRanked: Boolean = false,
    ): List<PersonalPick> {
        if (requireRanked) {
            val eligible = ranked.map { it.group.key }.toSet()
            displayed = displayed.filter { it.group.key in eligible }
        }
        fun isHidden(pick: PersonalPick) = catalogWorkKey(pick.group.book) in excluded || hidden(pick)
        val shown = displayed.filterNot(::isHidden)
        if (shown.size < limit) {
            val keys = displayed.map { catalogWorkKey(it.group.book) }.toSet()
            // Lazy: stop at the first free slots instead of keying and filtering every ranked pick.
            displayed = displayed + ranked.asSequence().filterNot {
                catalogWorkKey(it.group.book) in keys || isHidden(it)
            }.take(limit - shown.size).toList()
        }
        return displayed.filterNot(::isHidden).take(limit)
    }
}
