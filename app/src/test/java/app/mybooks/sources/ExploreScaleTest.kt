package app.mybooks.sources

import app.mybooks.data.Book
import app.mybooks.data.Follow
import app.mybooks.data.LitRpgPickContext
import app.mybooks.data.litRpgFeedPicks
import app.mybooks.data.matchedLitRpgSeries
import app.mybooks.data.PickBooksFeed
import app.mybooks.data.PickFeedProvider
import app.mybooks.data.PickFeedBatch
import kotlin.math.sqrt
import kotlin.math.ln
import kotlin.system.measureNanoTime
import org.junit.Assert.*
import org.junit.Test

private object ReferencePersonalDiscovery {
    private val words = Regex("[\\p{L}]{3,}")
    private val stopWords = "the and with that this from into their they when will have must more than only been them book books story author about which where what after before world life new one all his her she him its are was were but for not you your can has who now out get just first series novel audiobook unabridged edition best selling bestseller read readers also through against finds find everything something other every most while then each these those does much some both over under between without could would should never even being across back".split(' ').toSet()
    private fun tokens(book: CatalogBook): Set<String> = words.findAll(SearchRanking.normalize(book.description + " " + book.tags.joinToString(" ")))
        .map { it.value }.filter { it !in stopWords }.toSet()

    fun rank(candidates: List<CatalogBook>, saved: List<Book>, follows: List<Follow>, taste: List<Taste>, seed: CatalogBook? = null): List<PersonalPick> {
        val excluded = saved.map { catalogWorkKey(it.discoveryBook()) }.toSet() + taste.filter { it.verdict != "liked" }.map { catalogWorkKey(it.book) } + listOfNotNull(seed?.let(::catalogWorkKey))
        val liked = taste.filter { it.verdict == "liked" }.map { it.book }
        val libraryAuthors = saved.flatMap { LocalRecommender.authorsOf(it.author) }.filter { it != "unknown author" }.toSet()
        val seeds = if (seed != null) listOf(seed) else (liked + saved.sortedByDescending { it.lastPlayedAt }.take(12).map { it.discoveryBook() }).distinctBy(::catalogWorkKey)
        val groups = groupCatalog(candidates).filter { catalogWorkKey(it.book) !in excluded }
        val documents = (groups.map { it.book } + seeds).associate { catalogWorkKey(it) to tokens(it) }
        val counts = documents.values.flatMap { it }.groupingBy { it }.eachCount()
        fun weight(word: String) = ln(1.0 + documents.size.toDouble() / (1 + (counts[word] ?: 0)))
        fun similarity(a: Set<String>, b: Set<String>): Double {
            val shared = a.intersect(b)
            if (shared.size < 2) return 0.0
            val norm = sqrt(a.sumOf { weight(it) * weight(it) } * b.sumOf { weight(it) * weight(it) })
            return if (norm == 0.0) 0.0 else shared.sumOf { weight(it) * weight(it) } / norm
        }
        val local = LocalRecommender.recommend(candidates.map { it.toProfile() },
            taste.mapNotNull { t -> when (t.verdict) { "liked" -> Feedback(t.book.toProfile(), FeedbackKind.LIKED); "disliked" -> Feedback(t.book.toProfile(), FeedbackKind.DISLIKED); else -> null } },
            if (seed == null) Follows(follows.filter { it.kind == "author" }.map { it.name }.toSet(), follows.filter { it.kind == "series" }.map { it.name }.toSet()) else Follows(), limit = 100)
            .associateBy { it.book.identity }
        val ranked = groups.mapNotNull { g ->
            val doc = documents[catalogWorkKey(g.book)].orEmpty()
            val related = seeds.map { it to similarity(doc, documents[catalogWorkKey(it)].orEmpty()) }.maxByOrNull { it.second }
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

private object ReferenceExploreDialRanking {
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
        val remaining = ranked.toMutableList()
        val result = mutableListOf<PersonalPick>()
        while (remaining.isNotEmpty()) {
            val authors = mutableSetOf<String>()
            val series = mutableSetOf<String>()
            repeat(minOf(pageSize, remaining.size)) {
                fun authorKeys(pick: PersonalPick) = LocalRecommender.authorsOf(pick.group.book.author)
                    .map(::discoveryName).filter { it.isNotBlank() && it != "unknown author" }.toSet()
                fun seriesKey(pick: PersonalPick) = discoverySeries(pick.group.book.series)?.let(::discoveryName)
                val index = remaining.indexOfFirst { pick ->
                    authorKeys(pick).none { it in authors } && seriesKey(pick)?.let { it !in series } != false
                }.takeIf { it >= 0 } ?: 0
                val pick = remaining.removeAt(index)
                result += pick
                authors += authorKeys(pick)
                seriesKey(pick)?.let { series += it }
            }
        }
        return result
    }

    fun rank(candidates: List<CatalogBook>, saved: List<Book>, follows: List<Follow>, taste: List<Taste>,
             interested: List<CatalogBook> = emptyList(), distance: ExploreDistance = ExploreDistance.Close,
             freshGenre: String? = null, litRpg: LitRpgPickContext? = null, trustedGenreResults: Boolean = false): List<PersonalPick> {
        val excluded = taste.filter { it.verdict != "liked" }.map { catalogWorkKey(it.book) }.toSet() +
            saved.map { catalogWorkKey(it.discoveryBook()) } + interested.map(::catalogWorkKey)
        val groups = groupCatalog(candidates).filter { catalogWorkKey(it.book) !in excluded }
        if (freshGenre != null) return groups.filter { b ->
            val genre = discoveryName(freshGenre)
            trustedGenreResults || genres(b.book).any { discoveryName(it) == genre } || b.book.tags.any { discoveryName(it) == genre }
        }.map { g ->
            val quality = quality(g.book)
            PersonalPick(g, quality?.let { "$freshGenre · supported by ${it.second} ratings" } ?: "$freshGenre · ratings unavailable", quality?.first ?: 0.0)
        }.sortedWith(compareByDescending<PersonalPick> { it.score }.thenBy { it.group.key }).let { diversePages(it) }

        val positive = taste.filter { it.verdict == "liked" }.map { it.book }
        val seeds = (positive + interested + saved.filter(PersonalDiscovery::hasListened).map { it.discoveryBook() } + saved.map { it.discoveryBook() }).distinctBy(::catalogWorkKey)
            .filterNot { seed -> taste.any { it.verdict != "liked" && catalogWorkKey(it.book) == catalogWorkKey(seed) } }
        val personal = ReferencePersonalDiscovery.rank(candidates, saved, follows, taste + interested.map { Taste(it, "liked") }).associateBy { catalogWorkKey(it.group.book) }
        val tierPicks = litRpg?.let { litRpgFeedPicks(it, positive).associateBy { pick -> pick.series.id } }.orEmpty()
        val seedAffinities = seeds.associateWith(::affinities)
        val seedGenres = seeds.associateWith(::genres)
        val dominant = seeds.flatMap { seedGenres[it].orEmpty() }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        val familiarAuthors = seeds.flatMap { LocalRecommender.authorsOf(it.author) }.toSet() + follows.filter { it.kind == "author" }.flatMap { LocalRecommender.authorsOf(it.name) }
        val familiarSeries = (seeds.mapNotNull { discoverySeries(it.series) } + follows.filter { it.kind == "series" }.map { it.name }).map(::discoveryName).toSet()
        val hasSignals = seeds.isNotEmpty() || follows.isNotEmpty()
        return groups.mapNotNull { g ->
            val book = g.book
            val tier = litRpg?.let { matchedLitRpgSeries(it.index, book) }?.let { tierPicks[it] }
            val match = personal[catalogWorkKey(book)] ?: tier?.let { PersonalPick(g, "From your LitRPG series preferences", it.score) }
            val candidateAffinities = affinities(book)
            val candidateGenres = genres(book)
            val affinity = seeds.firstNotNullOfOrNull { seed -> seedAffinities[seed].orEmpty().intersect(candidateAffinities).firstOrNull()?.let { seed to it } }
            val familiar = LocalRecommender.authorsOf(book.author).any { it in familiarAuthors } || discoverySeries(book.series)?.let(::discoveryName) in familiarSeries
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


private object ReferenceExploreSuggestions {
    /** Explicit metadata only. Duplicate offers count as one work, and descriptions never invent tags. */
    fun topics(taxonomy: List<BrowseTopic>, saved: List<Book>, follows: List<Follow>, metadata: List<CatalogBook>): List<ExploreTopic> {
        val local = saved.map { catalogWorkKey(it.discoveryBook()) }.toSet()
        val followed = discoveryFollows(follows)
        val works = metadata.groupBy(::catalogWorkKey).map { (_, offers) ->
            offers.first().copy(tags = offers.flatMap { it.tags }.distinctBy(::topicKey))
        }
        val personal = works.filter { catalogWorkKey(it) in local || followed.any { target -> matchesDiscoveryTarget(it, target) && target.kind in setOf("author", "series") } }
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
        val localAuthors = explicit.filter { it.kind == "author" }.map { it.name } + saved.sortedByDescending { it.lastPlayedAt }.flatMap { displayAuthors(it.author) }
        val localSeries = explicit.filter { it.kind == "series" }.map { it.name } + saved.mapNotNull { discoverySeries(it.series) }
        val localKeys = saved.map { catalogWorkKey(it.discoveryBook()) }.toSet()
        val seedTags = metadata.filter { catalogWorkKey(it) in localKeys || explicit.any { t -> t.kind in setOf("author", "series") && matchesDiscoveryTarget(it, t) } }
            .flatMap { it.tags }.map(::topicKey).toSet()
        val related = metadata.distinctBy(::catalogWorkKey).filter { b -> b.tags.any { topicKey(it) in seedTags } }
        fun clean(names: List<String>) = names.map(String::trim).filter { it.isNotBlank() && !it.equals("unknown author", true) }.distinctBy(::discoveryName).take(24)
        return ExploreEntities(clean(localAuthors + related.flatMap { displayAuthors(it.author) }),
            clean(localSeries + related.mapNotNull { discoverySeries(it.series) }))
    }
}


/** The reference implementations above intentionally retain the pre-optimization algorithms. */
class ExploreScaleTest {
    private data class Fixture(val saved: List<Book>, val taste: List<Taste>, val follows: List<Follow>,
        val candidates: List<CatalogBook>, val taxonomy: List<BrowseTopic>)

    private fun fixture(savedCount: Int = 500, tasteCount: Int = 300, followCount: Int = 100, candidateCount: Int = 3000): Fixture {
        val tags = listOf("Fantasy", "History", "Science fiction", "Mystery", "Romance", "Witty", "Mythology", "Satire")
        val descriptions = listOf("witty space galaxy robot", "satirical historical empire century",
            "mythology magic dragon kingdom", "lyrical detective murder investigation", "historical empire century",
            "funny romance marriage", "poetic storytelling space planet", "absurd folklore voice legend")
        fun catalog(index: Int, prefix: String, authors: Int) = CatalogBook(
            "source-${index % 5}", "$prefix-$index", "$prefix Book $index", "Writer ${index % authors}",
            description = descriptions[index % descriptions.size],
            series = "Series ${index % 120} #${index % 9 + 1}",
            tags = listOf(tags[index % tags.size], tags[(index + 1) % tags.size], "Shared", "shared"),
            language = listOf("en", "no", "de", "es", "fr")[index % 5],
            goodreadsRating = 4.0 + (index % 10) * .1, goodreadsRatingCount = 4000 + index,
        )
        val saved = (0 until savedCount).map { index ->
            val book = catalog(index, "Saved", 20)
            // Book stores prose rather than catalog tags. Taste and catalog offers retain explicit tags.
            Book(id = "saved-$index", title = book.title, author = book.author,
                description = book.description + " " + book.tags.joinToString(" "),
                sourceId = book.sourceId, sourceBookId = book.id, series = book.series,
                finished = index % 2 == 0, lastPlayedAt = index.toLong(), addedAt = 0)
        }
        val taste = (0 until tasteCount).map { index -> Taste(catalog(index, "Rated", 20),
            when (index % 10) { 0 -> "disliked"; 1 -> "hidden"; else -> "liked" }) }
        val follows = (0 until followCount).map { index ->
            if (index < 40) Follow("author", "Writer $index") else Follow("series", "Series ${index - 40}")
        }
        val candidates = (0 until candidateCount).map { catalog(it, "Catalog", 40) }
        val taxonomy = (0 until 5).flatMap { source -> tags.mapIndexed { index, tag ->
            BrowseTopic("source-$source", "$source-$index", tag, 100 + index, if (index % 2 == 0) "tag" else "category")
        } }
        return Fixture(saved, taste, follows, candidates, taxonomy)
    }

    @Test fun personalSimilarityMatchesOriginalScoresReasonsAndOrderAtScale() {
        val data = fixture()
        PersonalDiscovery.rank(data.candidates, data.saved, data.follows, data.taste)
        ReferencePersonalDiscovery.rank(data.candidates, data.saved, data.follows, data.taste)
        var expected = emptyList<PersonalPick>()
        val before = measureNanoTime {
            expected = ReferencePersonalDiscovery.rank(data.candidates, data.saved, data.follows, data.taste)
        } / 1_000_000.0
        var actual = emptyList<PersonalPick>()
        val after = measureNanoTime {
            actual = PersonalDiscovery.rank(data.candidates, data.saved, data.follows, data.taste)
        } / 1_000_000.0
        println("ExploreScale PersonalDiscovery original: $before ms; optimized: $after ms")
        assertEquals(expected, actual)
        val small = fixture(30, 24, 16, 120)
        val candidates = small.candidates + small.candidates.take(4).map { it.copy(sourceId = "alternate") } +
            listOf(CatalogBook("empty", "empty", "Empty", "Unknown author"))
        listOf(null, small.taste.first().book, candidates.last()).forEach { seed ->
            assertEquals("seed=${seed?.id}",
                ReferencePersonalDiscovery.rank(candidates, small.saved, small.follows, small.taste, seed),
                PersonalDiscovery.rank(candidates, small.saved, small.follows, small.taste, seed))
        }
        assertEquals(ReferencePersonalDiscovery.rank(candidates, emptyList(), emptyList(), emptyList()),
            PersonalDiscovery.rank(candidates, emptyList(), emptyList(), emptyList()))
    }

    // Shared CI runners execute lint and unit tests concurrently on 2 vCPUs; keep the strict 1.5s budget locally.
    private val scaleBudgetMs = if (System.getenv("CI").equals("true", ignoreCase = true)) 10_000.0 else 1_500.0

    @Test fun everyDistanceRanksLargeLibraryWithinBudget() {
        val data = fixture()
        // The broad legacy fixture follows all forty candidate authors. Add unfamiliar writers
        // with real affinity evidence so the new mutually exclusive lanes each do useful work.
        val unfamiliar = (0 until 240).map { index ->
            CatalogBook("source-0", "unfamiliar-$index", "Unfamiliar Story $index", "New Writer $index",
                description = "witty historical empire century", series = "New Saga $index #1", tags = listOf("History"),
                goodreadsRating = 4.8, goodreadsRatingCount = if (index < 120) 5 else 9000)
        }
        val candidates = data.candidates + unfamiliar
        ExploreDistance.entries.forEach { distance ->
            ExploreDialRanking.rank(candidates, data.saved, data.follows, data.taste, distance = distance)
            var picks = emptyList<PersonalPick>()
            val elapsed = measureNanoTime {
                picks = ExploreDialRanking.rank(candidates, data.saved, data.follows, data.taste, distance = distance)
            } / 1_000_000.0
            println("ExploreScale rank $distance: $elapsed ms, ${picks.size} picks")
            assertTrue("$distance must retain supported results", picks.isNotEmpty())
            assertTrue("$distance ranking took $elapsed ms (budget $scaleBudgetMs ms)", elapsed < scaleBudgetMs)
        }
    }

    @Test fun rankingMatchesOriginalOrderScoresAndReasons() {
        val data = fixture(30, 24, 16, 120)
        // Include rejected duplicates, multi-author identities, alternate offers and missing metadata.
        val candidates = data.candidates + data.taste.take(3).map { it.book } +
            data.candidates.take(8).map { it.copy(sourceId = "other", id = "other-${it.id}", author = it.author + " & Second Writer") } +
            data.candidates.take(4).map { it.copy(sourceId = "alternate", id = "alt-${it.id}") } +
            listOf(CatalogBook("source-0", "unknown", "Unknown work", "Unknown author", tags = listOf("History")))
        val taste = data.taste + Taste(data.saved.first().discoveryBook(), "hidden") +
            Taste(candidates.last(), "liked") + Taste(data.taste.last().book, "hidden")
        val interested = data.candidates.takeLast(3)
        ExploreDistance.entries.forEach { distance ->
            assertEquals(distance.name,
                ReferenceExploreDialRanking.rank(candidates, data.saved, data.follows, taste, interested, distance),
                ExploreDialRanking.rank(candidates, data.saved, data.follows, taste, interested, distance))
        }
        listOf("Fantasy", "History", "Unknown category").forEach { genre ->
            listOf(false, true).forEach { trusted ->
                assertEquals("$genre trusted=$trusted",
                    ReferenceExploreDialRanking.rank(candidates, data.saved, data.follows, taste, interested, freshGenre = genre, trustedGenreResults = trusted),
                    ExploreDialRanking.rank(candidates, data.saved, data.follows, taste, interested, freshGenre = genre, trustedGenreResults = trusted))
            }
        }
    }

    @Test fun suggestionsMatchOriginalAndScaleAcrossFollows() {
        val data = fixture()
        val metadata = data.candidates + data.saved.map { it.discoveryBook().copy(tags = listOf("Fantasy", "Shared")) }
        ExploreSuggestions.topics(data.taxonomy, data.saved, data.follows, metadata)
        ExploreSuggestions.entities(data.saved, data.follows, metadata)
        val elapsed = measureNanoTime {
            assertTrue(ExploreSuggestions.topics(data.taxonomy, data.saved, data.follows, metadata).isNotEmpty())
            assertTrue(ExploreSuggestions.entities(data.saved, data.follows, metadata).authors.isNotEmpty())
        } / 1_000_000.0
        println("ExploreScale suggestions: $elapsed ms")
        assertTrue("Suggestions took $elapsed ms (budget $scaleBudgetMs ms)", elapsed < scaleBudgetMs)
        val small = fixture(25, 20, 20, 100)
        val oddFollows = small.follows + listOf(Follow("author", "The Writer 3"), Follow("author", "Writer 2 & Writer 4"),
            Follow("series", "The Series 7 #2"), Follow("series", " "), Follow("narrator", "Writer 5"))
        val offers = small.candidates + small.saved.map { it.discoveryBook().copy(tags = listOf("Fantasy", "Shared")) } +
            small.candidates.take(10).map { it.copy(sourceId = "alternate", tags = listOf("History", "shared")) }
        assertEquals(ReferenceExploreSuggestions.topics(small.taxonomy, small.saved, oddFollows, offers),
            ExploreSuggestions.topics(small.taxonomy, small.saved, oddFollows, offers))
        assertEquals(ReferenceExploreSuggestions.entities(small.saved, oddFollows, offers),
            ExploreSuggestions.entities(small.saved, oddFollows, offers))
    }

    @Test fun feedSeedIndexKeepsOriginalScoresAndAuthorLaneOrder() {
        val data = fixture()
        val likes = data.taste.filter { it.verdict == "liked" }.map { it.book }
        fun configured() = PickBooksFeed(PickFeedProvider { _, _, _ -> PickFeedBatch(emptyList()) }, pageSize = 600).also {
            it.configure(likes, data.candidates, emptySet(), "scale")
        }
        configured()
        lateinit var feed: PickBooksFeed
        val elapsed = measureNanoTime { feed = configured() } / 1_000_000.0
        println("ExploreScale PickBooks feed: $elapsed ms")
        assertTrue("Feed configuration took $elapsed ms (budget $scaleBudgetMs ms)", elapsed < scaleBudgetMs)
        // configure's pool limit is 600. Its cached/starter work keys are unique in this fixture.
        val keyedLikes = likes.associateBy(::catalogWorkKey)
        val seedTags = keyedLikes.values.map { it.tags.map(SearchRanking::normalize).toSet() }
        val seedAuthors = keyedLikes.values.map { LocalRecommender.authorsOf(it.author) }
        val reference = data.candidates.take(600).withIndex().sortedWith(
            compareByDescending<IndexedValue<CatalogBook>> { (_, book) ->
                val tags = book.tags.map(SearchRanking::normalize).toSet()
                val authors = LocalRecommender.authorsOf(book.author)
                seedTags.count { (it intersect tags).isNotEmpty() } * 5 +
                    seedAuthors.count { (it intersect authors).isNotEmpty() } * 2
            }.thenBy { it.index }).map { it.value }
        val lanes = linkedMapOf<String, ArrayDeque<CatalogBook>>()
        reference.forEach { lanes.getOrPut(SearchRanking.normalize(it.author)) { ArrayDeque() }.addLast(it) }
        val expected = buildList {
            while (lanes.values.any { it.isNotEmpty() }) lanes.values.forEach { if (it.isNotEmpty()) add(it.removeFirst()) }
        }
        assertEquals(expected.map(::catalogWorkKey), feed.state.value.books.map(::catalogWorkKey))
    }
}
