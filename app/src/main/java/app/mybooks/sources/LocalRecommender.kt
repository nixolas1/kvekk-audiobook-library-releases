package app.mybooks.sources

import kotlin.math.sqrt

/** Source-independent view of a book for local scoring. */
data class BookProfile(
    val sourceId: String,
    val id: String,
    val title: String,
    val author: String,
    val series: String? = null,
    val tags: List<String> = emptyList(),
) {
    /** Works across sources: same title and author set means the same book, whatever the source IDs. */
    val identity: String get() = catalogWorkKey(CatalogBook(sourceId, id, title, author))
}

fun CatalogBook.toProfile() = BookProfile(sourceId, id, title, author, series, tags)

/** Explicit user feedback only. Passive signals (e.g. listening that ran past a sleep timer) are not representable. */
enum class FeedbackKind(val weight: Double) {
    FINISHED(0.0),
    LIKED(1.5),
    DISLIKED(-1.5),
    ABANDONED(-1.0),
    NOT_INTERESTED(-2.0),
}

data class Feedback(val book: BookProfile, val kind: FeedbackKind)

data class Follows(
    val authors: Set<String> = emptySet(),
    val series: Set<String> = emptySet(),
    val tags: Set<String> = emptySet(),
)

data class Recommendation(val book: BookProfile, val score: Double, val reasons: List<String>)

/**
 * Local, explainable ranking of candidate books. Scores come only from the user's own follows and
 * feedback matched against author, series and tags; there is no population signal. Anything with
 * no supporting evidence scores 0 and is not returned.
 */
object LocalRecommender {
    const val FOLLOW_AUTHOR = 5.0
    const val FOLLOW_SERIES = 4.0
    const val FOLLOW_TAG = 1.0
    const val AUTHOR_FEEDBACK = 1.5
    const val SERIES_FEEDBACK = 1.2
    const val TAG_FEEDBACK = 0.6
    /** Catalog tags are noisy (a fantasy LitRPG tagged "Contemporary Romance"), so cap their total effect. */
    const val TAG_CAP = 3.0

    private val authorSplit = Regex("\\s*(?:,|&|\\band\\b|;)\\s*", RegexOption.IGNORE_CASE)
    private val seriesNumber = Regex("\\s*#\\s*[0-9.]+[a-z]?$|\\s*,?\\s*(book|vol\\.?|volume)\\s*[0-9.]+$", RegexOption.IGNORE_CASE)

    fun authorsOf(author: String): Set<String> =
        MetadataText.line(author, MetadataText.MAX_AUTHOR).split(authorSplit).map(SearchRanking::normalize).filter { it.isNotEmpty() }.toSet()

    fun seriesKey(series: String?): String? =
        series?.let { MetadataText.line(it, MetadataText.MAX_SERIES) }?.replace(seriesNumber, "")?.let(SearchRanking::normalize)?.ifEmpty { null }

    fun identityOf(title: String, author: String): String =
        catalogWorkKey(CatalogBook("identity", "", title, author))

    private fun tagSet(tags: List<String>) = tags.map(SearchRanking::normalize).filter { it.isNotEmpty() }.toSet()

    /**
     * Candidates already seen in [feedback] or [owned] (matched by [BookProfile.identity], not by
     * source ID) are excluded, so a rejected book does not return via another source and an
     * owned book is not suggested again.
     */
    fun recommend(
        candidates: List<BookProfile>,
        feedback: List<Feedback>,
        follows: Follows = Follows(),
        owned: Collection<BookProfile> = emptyList(),
        limit: Int = 20,
    ): List<Recommendation> {
        val known = HashSet<String>()
        feedback.forEach { known += it.book.identity }
        owned.forEach { known += it.identity }

        // Affinities learned from feedback. One book's tag weight is split so many-tag books do not dominate.
        val authorAff = HashMap<String, Double>()
        val seriesAff = HashMap<String, Double>()
        val tagAff = HashMap<String, Double>()
        // A later explicit preference corrects an earlier one; completion never becomes a like.
        feedback.groupBy { it.book.identity }.values.map { g -> g.lastOrNull { it.kind != FeedbackKind.FINISHED } ?: g.last() }.forEach { f ->
            val w = f.kind.weight
            authorsOf(f.book.author).forEach { authorAff.merge(it, w, { a, b -> a + b }) }
            seriesKey(f.book.series)?.let { seriesAff.merge(it, w, { a, b -> a + b }) }
            val tags = tagSet(f.book.tags)
            if (tags.isNotEmpty()) tags.forEach { tagAff.merge(it, w / sqrt(tags.size.toDouble()), { a, b -> a + b }) }
        }
        val followAuthors = follows.authors.flatMap { authorsOf(it) }.toSet()
        val followSeries = follows.series.mapNotNull(::seriesKey).toSet()
        val followTags = tagSet(follows.tags.toList())

        val best = LinkedHashMap<String, Recommendation>()
        for (c in candidates) {
            if (c.title.isBlank()) continue
            val identity = c.identity
            if (identity in known) continue
            val reasons = ArrayList<String>()
            var score = 0.0

            val cAuthors = authorsOf(c.author)
            val followedA = cAuthors.intersect(followAuthors)
            if (followedA.isNotEmpty()) { score += FOLLOW_AUTHOR; reasons += "You follow ${c.author}" }
            val aff = cAuthors.sumOf { authorAff[it] ?: 0.0 }
            if (aff != 0.0) { score += AUTHOR_FEEDBACK * aff; reasons += if (aff > 0) "You liked other books by ${c.author}" else "You disliked other books by ${c.author}" }

            val sKey = seriesKey(c.series)
            if (sKey != null) {
                if (sKey in followSeries) { score += FOLLOW_SERIES; reasons += "You follow the series ${c.series?.let { seriesName(it) }}" }
                val sAff = seriesAff[sKey] ?: 0.0
                if (sAff != 0.0) { score += SERIES_FEEDBACK * sAff; reasons += if (sAff > 0) "Same series as a book you liked" else "Same series as a book you disliked" }
            }

            val tags = tagSet(c.tags)
            val liked = tags.filter { (tagAff[it] ?: 0.0) > 0 }
            var tagScore = tags.sumOf { (tagAff[it] ?: 0.0) * TAG_FEEDBACK } + tags.count { it in followTags } * FOLLOW_TAG
            tagScore = tagScore.coerceIn(-TAG_CAP, TAG_CAP)
            if (tagScore != 0.0) {
                score += tagScore
                val shown = (tags.filter { it in followTags } + liked).distinct().take(3)
                if (tagScore > 0 && shown.isNotEmpty()) reasons += "Matches tags you like: ${shown.joinToString()}"
            }

            // Only positive, evidence-backed results are shown; net-negative means the user's feedback argues against it.
            if (score <= 0.0) continue
            val rec = Recommendation(c, score, reasons)
            val prev = best[identity]
            if (prev == null || rec.score > prev.score) best[identity] = rec
        }
        return best.values.sortedWith(compareByDescending<Recommendation> { it.score }.thenBy { it.book.identity }).take(limit.coerceIn(0, 100))
    }

    private fun seriesName(s: String) = MetadataText.line(s, MetadataText.MAX_SERIES).replace(seriesNumber, "")
}
