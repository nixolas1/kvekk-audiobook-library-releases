package app.mybooks.sources

/** Pure query normalization and result ranking for title-oriented search APIs. */
object SearchRanking {
    private val parens = Regex("\\s*[(\\[][^)\\]]*[)\\]]")
    private val stop = setOf("the", "a", "an", "of", "and")

    fun normalize(text: String): String =
        replaceUnicodePattern(
            replaceUnicodePattern(decomposeUnicode(MetadataText.line(text), compatibility = false), "\\p{Mn}+", "").lowercase(),
            "[^\\p{L}\\p{N}]+", " ",
        ).trim()

    private fun tokens(text: String): List<String> = normalize(text).split(' ').filter { it.isNotEmpty() }

    private val articles = setOf("the", "a", "an")

    /** Words that only describe the recording or file, never the work. A bracket made solely of these may be dropped. */
    private val annotationWords = setOf(
        "unabridged", "abridged", "audiobook", "mp3", "m4b", "m4a", "opus", "flac", "aac", "ogg", "full", "cast", "fullcast",
        "dramatized", "dramatised", "chapterized", "chapterised", "retail", "edition", "multivoice", "multi", "voice",
        "surround", "stereo", "kbps", "kbit", "bitrate", "ch", "hq",
    )
    private val bitrateWord = Regex("\\d+(kbps|kbit|ch)")
    private val bracketGroup = Regex("\\s*[(\\[]([^)\\]]*)[)\\]]")
    private val seriesLabel = Regex("\\s+#\\s*([^#]*)$")
    private val number = Regex("\\d+(?:\\.\\d+)?")

    private fun isAnnotation(inner: String): Boolean {
        val words = normalize(inner).replace("audio book", "audiobook").split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        val numericOk = words.any { bitrateWord.matches(it) || it in setOf("kbps", "kbit", "bitrate", "ch") }
        return words.all { it in annotationWords || bitrateWord.matches(it) || (numericOk && it.all(Char::isDigit)) }
    }

    /** Removes known audiobook bracket annotations ("(Unabridged)", "[MP3 128 kbps]"); other brackets such as "(Book 1)" stay. */
    fun stripAnnotations(title: String): String =
        MetadataText.line(title).replace(bracketGroup) { if (isAnnotation(it.groupValues[1])) "" else it.value }.trim()

    /** Drops one leading "the/a/an" from already-normalized text, unless that would leave nothing. */
    fun withoutLeadingArticle(normalized: String): String {
        val first = normalized.substringBefore(' ')
        val rest = normalized.substringAfter(' ', "")
        return if (first in articles && rest.isNotEmpty()) rest else normalized
    }

    /** Series display text is "Name" or "Name #label". */
    fun seriesName(series: String?): String = series?.let { MetadataText.line(it, MetadataText.MAX_SERIES) }?.replace(seriesLabel, "")?.trim().orEmpty()

    /** Numeric position of "Name #1" / "Name #2.5"; null when absent or non-numeric such as "#Omnibus". */
    fun seriesPosition(series: String?): Double? =
        series?.let { seriesLabel.find(MetadataText.line(it, MetadataText.MAX_SERIES)) }?.groupValues?.get(1)?.let { number.find(it)?.value?.toDoubleOrNull() }

    /**
     * Ordered, distinct queries to try: the original, then without bracketed text, then before a
     * subtitle colon, each also without a leading article. E.g. "We Are Legion (We Are Bob)" finds
     * nothing but "We Are Legion" does; "The Culture" is also tried as "Culture".
     */
    fun queryVariants(query: String): List<String> {
        val q = MetadataText.line(query)
        val noParens = q.replace(parens, "").trim()
        val noSubtitle = noParens.substringBefore(':').trim()
        val base = listOf(q, noParens, noSubtitle)
        val unarticled = base.mapNotNull { v ->
            val first = v.substringBefore(' ')
            val rest = v.substringAfter(' ', "").trim()
            if (first.lowercase() in articles && rest.length >= 2) rest else null
        }
        return (listOf(q) + (base + unarticled).filter { it.length >= 2 }).filter { it.isNotEmpty() }.distinct()
    }

    private const val EXACT_TITLE = 1000
    private const val TITLE_PREFIX = 700
    private const val TITLE_PHRASE = 500
    private const val ALL_TITLE_WORDS = 300
    /** Results covering less than this share of the query words are dropped from the merged list. */
    private const val MIN_COVERAGE = 0.3

    private class Scored(val book: CatalogBook, val score: Int, val seriesStrong: Boolean)

    /** Words of [query] without leading article and stop words (all words when only stop words remain). */
    private fun significantTokens(query: String): List<String> {
        val qTokens = withoutLeadingArticle(normalize(query)).split(' ').filter { it.isNotEmpty() }
        return qTokens.filter { it !in stop }.ifEmpty { qTokens }
    }

    /** Higher is a better match. 0 means no title/author/series overlap with [query]. */
    fun score(query: String, book: CatalogBook): Int = scored(query, book).score

    /** Score plus whether the book's series name equals the query or holds every significant query word. */
    private fun scored(query: String, book: CatalogBook): Scored {
        val q = withoutLeadingArticle(normalize(query))
        if (q.isEmpty()) return Scored(book, 0, false)
        val title = withoutLeadingArticle(normalize(stripAnnotations(book.title)))
        val qTokens = q.split(' ').filter { it.isNotEmpty() }
        val tTokens = title.split(' ').filter { it.isNotEmpty() }.toSet()
        val significant = significantTokens(query)
        val authorTokens = tokens(book.author).toSet()
        val seriesNorm = withoutLeadingArticle(normalize(seriesName(book.series)))
        val sTokens = seriesNorm.split(' ').filter { it.isNotEmpty() }.toSet()
        var s = 0
        when {
            title == q -> s += EXACT_TITLE
            title.startsWith("$q ") -> s += TITLE_PREFIX
            " $q " in " $title " -> s += TITLE_PHRASE
            significant.all { it in tTokens } -> s += ALL_TITLE_WORDS
            else -> s += 100 * significant.count { it in tTokens } / maxOf(1, significant.size)
        }
        // A named series outranks incidental title words ("Culture Code" for the Culture novels) but not an exact title.
        var seriesStrong = false
        when {
            seriesNorm.isEmpty() -> {}
            seriesNorm == q -> { s += 800; seriesStrong = true }
            significant.all { it in sTokens } -> { s += 550; seriesStrong = true }
            else -> s += 100 * significant.count { it in sTokens } / significant.size
        }
        val authorAll = significant.all { it in authorTokens }
        when {
            authorAll && authorTokens.isNotEmpty() -> s += 350
            significant.any { it in authorTokens } -> s += 50
        }
        // "iain banks culture": no single field has every word, together they do.
        if (significant.size >= 2 && significant.all { it in tTokens || it in sTokens || it in authorTokens } &&
            !authorAll && !significant.all { it in tTokens } && !significant.all { it in sTokens }) s += 300
        // Shorter extra title text means closer to what was typed; within a matched series, position decides instead.
        if (!seriesStrong) s -= minOf(40, maxOf(0, tTokens.size - qTokens.size))
        return Scored(book, s, seriesStrong)
    }

    private fun order(query: String, books: List<CatalogBook>): List<Scored> =
        books.distinctBy { it.sourceId to it.id }.map { scored(query, it) }.sortedWith(
            compareByDescending<Scored> { it.score }
                .thenBy { it.book.series.let(::seriesName).let(::normalize).ifEmpty { "\uFFFF" } }
                .thenBy { seriesPosition(it.book.series) ?: Double.MAX_VALUE }
                .thenBy { normalize(it.book.title) }
                .thenBy { it.book.sourceId }
                .thenBy { it.book.id },
        )

    /**
     * Deterministic ranking, independent of provider order: score, then series (so a series reads in
     * reading order), then title, source and id. Drops duplicate ids and zero-score items unless that would empty the list.
     */
    fun rank(query: String, books: List<CatalogBook>): List<CatalogBook> {
        val ordered = order(query, books)
        return ordered.filter { it.score > 0 }.ifEmpty { ordered }.map { it.book }
    }

    /** Like [rank] but keeps every item (weak matches sort last); used to merge several providers. */
    fun rankAll(query: String, books: List<CatalogBook>): List<CatalogBook> = order(query, books).map { it.book }

    private fun stem(t: String): String = when {
        t.length > 3 && t.endsWith("es") -> t.dropLast(2)
        t.length > 3 && t.endsWith("s") -> t.dropLast(1)
        else -> t
    }

    /**
     * Fraction (0..1) of the significant query words (stop words removed, plurals stemmed) found in the
     * book's title, author or series. A query that is the book's ISBN counts as full coverage.
     */
    fun coverage(query: String, book: CatalogBook): Double {
        val digits = query.filter { it != '-' && !it.isWhitespace() }
        if ((digits.length == 10 || digits.length == 13) && digits.all { it.isDigit() || it == 'X' || it == 'x' }) {
            val isbn = book.isbn?.filter { it != '-' && !it.isWhitespace() }
            if (isbn != null && isbn.equals(digits, ignoreCase = true)) return 1.0
        }
        val sig = significantTokens(query).map(::stem)
        if (sig.isEmpty()) return 0.0
        val have = (tokens(book.title) + tokens(book.author) + tokens(seriesName(book.series))).map(::stem).toSet()
        return sig.count { it in have }.toDouble() / sig.size
    }

    private fun tier(score: Int): Int = when {
        score >= EXACT_TITLE -> 4
        score >= TITLE_PREFIX -> 3
        score >= TITLE_PHRASE -> 2
        score >= ALL_TITLE_WORDS -> 1
        else -> 0
    }

    /**
     * Ranking for the merged multi-source list: [rankAll] order, minus results covering under 30% of the
     * query words (kept if that would leave nothing), then within each equal-relevance tier results
     * alternate between sources so one source cannot fill page one. Tiers holding a strong series match
     * keep reading order instead. Deterministic and independent of input order.
     */
    fun rankMerged(query: String, books: List<CatalogBook>): List<CatalogBook> {
        val ordered = order(query, books)
        val related = ordered.filter { coverage(query, it.book) >= MIN_COVERAGE }.ifEmpty { ordered }
        val out = ArrayList<CatalogBook>(related.size)
        var i = 0
        while (i < related.size) {
            val t = tier(related[i].score)
            var j = i
            while (j < related.size && tier(related[j].score) == t) j++
            val group = related.subList(i, j)
            if (group.any { it.seriesStrong }) out.addAll(group.map { it.book }) else {
                val queues = group.map { it.book }.groupBy { it.sourceId }.values.toList() // insertion order = first appearance
                var round = 0
                while (out.size < j) {
                    queues.forEach { if (round < it.size) out.add(it[round]) }
                    round++
                }
            }
            i = j
        }
        return out
    }

    /**
     * Title-only form of [query] ("dune frank herbert" -> "dune"), voted by results that cover every significant query word:
     * the covering result's author words are dropped from the query. Most common candidate wins; ties go to the earlier (higher-ranked) result.
     */
    fun titleOnlyQuery(query: String, results: List<CatalogBook>): String? {
        val words = query.trim().split(Regex("\\s+")).map { it to normalize(it) }.filter { it.second.isNotEmpty() }
        val significant = words.map { it.second }.filter { it !in stop }.toSet()
        if (significant.size < 2) return null
        val original = words.joinToString(" ") { it.second }
        val votes = linkedMapOf<String, Int>()
        for (book in results) {
            val authorWords = creditWords(book.author)
            if (authorWords.isEmpty()) continue
            val haystack = tokens("${book.title} ${book.author} ${book.series.orEmpty()}").toSet()
            if (!haystack.containsAll(significant)) continue
            val kept = words.filter { it.second !in authorWords }
            if (kept.none { it.second !in stop }) continue
            if (kept.joinToString(" ") { it.second } == original) continue
            val candidate = kept.joinToString(" ") { it.first }
            votes[candidate] = (votes[candidate] ?: 0) + 1
        }
        return votes.maxByOrNull { it.value }?.key
    }
}
