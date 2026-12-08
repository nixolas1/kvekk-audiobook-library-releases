package app.mybooks.sources

import app.mybooks.data.Book
import app.mybooks.data.Follow
import app.mybooks.sources.audible.audibleDisplayTitle
import kotlinx.serialization.Serializable
import kotlin.math.ln
import kotlin.math.sqrt
import java.time.LocalDate

@Serializable
data class DiscoveryTarget(val kind: String, val name: String, val author: String? = null) {
    val key: String get() = "$kind:${discoveryName(name)}"
}

fun discoveryName(value: String) = SearchRanking.withoutLeadingArticle(SearchRanking.normalize(value))
fun discoverySeries(value: String?): String? = value?.let { MetadataText.line(it, MetadataText.MAX_SERIES) }?.replace(seriesSuffix, "")?.trim()?.takeIf(String::isNotBlank)
private val seriesSuffix = Regex("\\s*(?:#|,?\\s+(?:book|vol\\.?|volume)\\s+)\\d+(?:[.\\d–, -]*\\d)?[a-z]?$", RegexOption.IGNORE_CASE)
private val extraWords = Regex("\\b(omnibus|collection|anthology|boxed|box set|stories|novella|short story)\\b", RegexOption.IGNORE_CASE)
private val words = Regex("[\\p{L}]{3,}")
private val stopWords = "the and with that this from into their they when will have must more than only been them book books story author about which where what after before world life new one all his her she him its are was were but for not you your can has who now out get just first series novel audiobook unabridged edition best selling bestseller read readers also through against finds find everything something other every most while then each these those does much some both over under between without could would should never even being across back".split(' ').toSet()

fun Book.discoveryBook() = CatalogBook(sourceId ?: "library", sourceBookId ?: id, displayTitle(), author, description, coverUrl, series,
    durationMs = durationMs, sizeBytes = sizeBytes, releaseDate = releaseDate, narrator = narrator)

/** Clean legacy Audible subtitle artifacts in existing records without rewriting the library. */
internal fun Book.displayTitle(): String = if (sourceId == "audible" || sourceId == app.mybooks.sources.audible.AudibleSource.LIBRARY_SOURCE_ID) audibleDisplayTitle(title) else title

/** Shared work identity for completed books across catalog sources and recording variants. */
fun finishedDiscoveryWorkKeys(saved: List<Book>): Set<String> =
    saved.asSequence().filter { it.finished }.map { catalogWorkKey(it.discoveryBook()) }.toSet()

fun discoveryFollows(follows: List<Follow>): List<DiscoveryTarget> = follows.mapNotNull {
    val name = if (it.kind == "series") discoverySeries(it.name) else it.name.takeIf(String::isNotBlank)
    name?.let { name -> DiscoveryTarget(it.kind, name) }
}.distinctBy { it.key }

fun matchesDiscoveryTarget(book: CatalogBook, target: DiscoveryTarget): Boolean = when (target.kind) {
    "author", "releases" -> LocalRecommender.authorsOf(book.author).any { discoveryName(it) == discoveryName(target.name) }
    "narrator" -> LocalRecommender.authorsOf(target.name).map(::discoveryName).let { wanted ->
        wanted.isNotEmpty() && LocalRecommender.authorsOf(book.narrator.orEmpty()).map(::discoveryName).containsAll(wanted)
    }
    "series" -> discoveryName(discoverySeries(book.series).orEmpty()) == discoveryName(target.name) &&
        (target.author == null || sameSeriesAuthors(book.author, target.author))
    else -> true
}

data class Taste(val book: CatalogBook, val verdict: String)
data class PersonalPick(val group: CatalogGroup, val reason: String, val score: Double)
data class SeriesReadingList(val numbered: List<CatalogGroup>, val extras: List<CatalogGroup>, val next: CatalogGroup?)

/** A row is finished when any of its offers is a finished work. */
fun CatalogGroup.finishedIn(completed: Set<String>): Boolean = catalogWorkKey(book) in completed || offers.any { catalogWorkKey(it) in completed }

/** Extras, bundles and ambiguous positions cannot become the next main book. */
fun seriesReadingList(groups: List<CatalogGroup>, saved: List<Book>): SeriesReadingList {
    val (main, extras) = groups.partition { g ->
        val raw = g.book.series?.substringAfterLast('#', "")?.trim().orEmpty()
        val n = raw.toIntOrNull()
        n != null && n > 0 && !extraWords.containsMatchIn(g.book.title)
    }
    val ordered = main.sortedWith(compareBy({ SearchRanking.seriesPosition(it.book.series) }, { it.book.title }))
    val completed = finishedDiscoveryWorkKeys(saved)
    val positions = ordered.groupBy { SearchRanking.seriesPosition(it.book.series) }
    // Continue after the furthest explicitly finished main book; without history, start at 1.
    // A missing next position or conflicting authors/positions cannot support a next-book claim.
    val anchor = ordered.filter { it.finishedIn(completed) }
        .mapNotNull { SearchRanking.seriesPosition(it.book.series) }.maxOrNull() ?: 0.0
    var expected = anchor + 1
    var next: CatalogGroup? = null
    for ((position, entries) in positions.filterKeys { it != null && it > anchor }) {
        val authors = ordered.map { seriesAuthorIdentity(it.book.author) }
        if (authors.distinct().size > 1 || authors.any { it.isEmpty() || "unknown author" in it }) break
        if (position != expected || entries.size != 1) break
        val entry = entries.single()
        if (!entry.finishedIn(completed)) { next = entry; break }
        expected++
    }
    return SeriesReadingList(ordered, extras.sortedBy { it.book.title }, next)
}

object PersonalDiscovery {
    /** Local descriptive similarity: inspectable, no network or model billing. */
    private fun tokens(book: CatalogBook): Set<String> = words.findAll(SearchRanking.normalize(book.description + " " + book.tags.joinToString(" ")))
        .map { it.value }.filter { it !in stopWords }.toSet()

    fun targets(saved: List<Book>, follows: List<Follow>, taste: List<Taste>): List<DiscoveryTarget> {
        val explicit = discoveryFollows(follows)
        val library = saved.sortedByDescending { it.lastPlayedAt }
        val seeds = taste.filter { it.verdict == "liked" }.map { it.book } + library.take(8).map { it.discoveryBook() }
        val series = (explicit.filter { it.kind == "series" } + library.mapNotNull { discoverySeries(it.series)?.let { name -> DiscoveryTarget("series", name) } }).distinctBy { it.key }
        val releases = (explicit.filter { it.kind == "author" }.map { it.copy(kind = "releases") } + library.filter(::hasListened)
            .flatMap { b -> LocalRecommender.authorsOf(b.author).filter { it != "unknown author" }.map { DiscoveryTarget("releases", it) } }).distinctBy { it.key }
        val authors = seeds.take(2).flatMap { b -> LocalRecommender.authorsOf(b.author).filter { it != "unknown author" }.map { DiscoveryTarget("author", it) } }
        val topics = topics(seeds).map { DiscoveryTarget("topic", it) }
        val pools = listOf(series, releases, topics.take(2), authors)
        // Interleave retrieval pools; the UI checks these in bounded pages with an explicit More action.
        return (0 until pools.maxOf { it.size }).flatMap { i -> pools.mapNotNull { it.getOrNull(i) } }.distinctBy { it.key }
    }

    fun hasListened(book: Book) = book.finished || book.lastPlayedAt > 0 || book.positionMs > 0 || book.trackIndex > 0

    /** Dates are attached to a specific recording; metadata-only publication dates are never used. */
    fun releases(candidates: List<CatalogBook>, saved: List<Book>, follows: List<Follow>, today: LocalDate = LocalDate.now()): List<PersonalPick> {
        val authors = (follows.filter { it.kind == "author" }.flatMap { LocalRecommender.authorsOf(it.name) } + saved.filter(::hasListened).flatMap { LocalRecommender.authorsOf(it.author) }).toSet()
        val series = discoveryFollows(follows).filter { it.kind == "series" }.map { discoveryName(it.name) }.toSet() + saved.mapNotNull { discoverySeries(it.series)?.let(::discoveryName) }
        val completed = finishedDiscoveryWorkKeys(saved)
        return groupCatalog(candidates.filter { b ->
            b.sourceId !in setOf(AudiobookDbSource.ID, "org.openlibrary.metadata", "library") &&
                (LocalRecommender.authorsOf(b.author).any { it in authors } || discoveryName(discoverySeries(b.series).orEmpty()) in series)
        }).mapNotNull { group ->
            if (catalogWorkKey(group.book) in completed) return@mapNotNull null
            val dated = group.offers.mapNotNull { b -> b.releaseDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let { b to it } }
                .filter { (_, date) -> !date.isBefore(today.minusDays(90)) }
                .sortedWith(compareBy<Pair<CatalogBook, LocalDate>>({ if (it.second.isAfter(today)) 0 else 1 }, { if (it.second.isAfter(today)) it.second.toEpochDay() else -it.second.toEpochDay() }))
            val (recording, date) = dated.firstOrNull() ?: return@mapNotNull null
            val upcoming = date.isAfter(today)
            PersonalPick(group.copy(book = group.displayOffer(recording)),
                "${if (upcoming) "Expected" else "Released"} $date", (if (upcoming) 1e9 - date.toEpochDay() else date.toEpochDay().toDouble()))
        }.sortedByDescending { it.score }
    }

    fun topics(seeds: List<CatalogBook>): List<String> {
        val lexicon = linkedMapOf(
            "Science fiction" to setOf("space", "galaxy", "spaceship", "planet", "alien", "robot", "interstellar"),
            "Fantasy" to setOf("magic", "wizard", "dragon", "magical", "sorcerer", "kingdom"),
            "Mystery" to setOf("detective", "murder", "investigation", "crime"),
            "History" to setOf("historian", "historical", "empire", "century"),
            "Romance" to setOf("romance", "romantic", "marriage"),
            "Thriller" to setOf("thriller", "conspiracy", "espionage"),
        )
        val all = seeds.flatMap(::tokens).toSet()
        return lexicon.mapValues { (_, terms) -> terms.count { it in all } }.filterValues { it > 0 }.entries.sortedByDescending { it.value }.map { it.key }
    }

    fun rank(candidates: List<CatalogBook>, saved: List<Book>, follows: List<Follow>, taste: List<Taste>, seed: CatalogBook? = null): List<PersonalPick> {
        val excluded = saved.map { catalogWorkKey(it.discoveryBook()) }.toSet() + taste.filter { it.verdict != "liked" }.map { catalogWorkKey(it.book) } + listOfNotNull(seed?.let(::catalogWorkKey))
        val liked = taste.filter { it.verdict == "liked" }.map { it.book }
        val libraryAuthors = saved.flatMap { LocalRecommender.authorsOf(it.author) }.filter { it != "unknown author" }.toSet()
        val seeds = if (seed != null) listOf(seed) else (liked + saved.sortedByDescending { it.lastPlayedAt }.take(12).map { it.discoveryBook() }).distinctBy(::catalogWorkKey)
        val groups = groupCatalog(candidates).filter { catalogWorkKey(it.book) !in excluded }
        val documents = (groups.map { it.book } + seeds).associate { catalogWorkKey(it) to tokens(it) }
        val counts = documents.values.flatMap { it }.groupingBy { it }.eachCount()
        val squaredWeights = counts.mapValues { (_, count) ->
            val weight = ln(1.0 + documents.size.toDouble() / (1 + count))
            weight * weight
        }
        data class Vector(val terms: Set<String>, val squaredNorm: Double)
        val vectors = documents.mapValues { (_, terms) -> Vector(terms, terms.sumOf { squaredWeights.getValue(it) }) }
        val emptyVector = Vector(emptySet(), 0.0)
        val seedVectors = seeds.map { it to (vectors[catalogWorkKey(it)] ?: emptyVector) }
        fun similarity(a: Vector, b: Vector): Double {
            var sharedCount = 0
            var sharedWeight = 0.0
            // Retain the original left-document term order and sqrt(product) for identical scores.
            for (term in a.terms) if (term in b.terms) {
                sharedCount++
                sharedWeight += squaredWeights.getValue(term)
            }
            if (sharedCount < 2) return 0.0
            val norm = sqrt(a.squaredNorm * b.squaredNorm)
            return if (norm == 0.0) 0.0 else sharedWeight / norm
        }
        val local = LocalRecommender.recommend(candidates.map { it.toProfile() },
            taste.mapNotNull { t -> when (t.verdict) { "liked" -> Feedback(t.book.toProfile(), FeedbackKind.LIKED); "disliked", "not-for-me" -> Feedback(t.book.toProfile(), FeedbackKind.DISLIKED); else -> null } },
            if (seed == null) Follows(follows.filter { it.kind == "author" }.map { it.name }.toSet(), follows.filter { it.kind == "series" }.map { it.name }.toSet()) else Follows(), limit = 100)
            .associateBy { it.book.identity }
        val ranked = groups.mapNotNull { g ->
            val doc = vectors[catalogWorkKey(g.book)] ?: emptyVector
            val related = seedVectors.map { (book, vector) -> book to similarity(doc, vector) }.maxByOrNull { it.second }
            val rule = local[g.book.toProfile().identity]
            val relation = related?.takeIf { it.second >= .12 }
            val sameAuthor = seed?.takeIf { LocalRecommender.authorsOf(it.author).intersect(LocalRecommender.authorsOf(g.book.author)).isNotEmpty() }
            val familiarAuthor = seed == null && LocalRecommender.authorsOf(g.book.author).any { it in libraryAuthors }
            val score = (rule?.score ?: 0.0) + (relation?.second ?: 0.0) * 6 + (if (sameAuthor != null) 2 else 0) + (if (familiarAuthor) 1 else 0)
            if (score <= 0) return@mapNotNull null
            val reason = rule?.reasons?.firstOrNull() ?: relation?.let { "Related to ${it.first.title}" } ?: if (sameAuthor != null) "Also by ${sameAuthor.author}" else "An author in your library"
            PersonalPick(g, reason, score)
        }.sortedWith(compareByDescending<PersonalPick> { it.score }.thenBy { it.group.key })
        val authorCounts = mutableMapOf<String, Int>(); val seriesSeen = mutableSetOf<String>()
        return ranked.filter { pick ->
            val author = discoveryName(pick.group.book.author)
            val series = discoverySeries(pick.group.book.series)?.let(::discoveryName)
            if ((authorCounts[author] ?: 0) >= 2 || (series != null && series in seriesSeen)) false
            else { authorCounts[author] = (authorCounts[author] ?: 0) + 1; if (series != null) seriesSeen += series; true }
        }.take(30)
    }
}
