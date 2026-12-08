package app.mybooks.sources

/**
 * Detail-screen offer matching. Stricter than "anything containing the title" and looser than
 * [catalogWorkKey]: it also recognises a same-author, same-title offer whose title is decorated with
 * a series label ("Title - Series 6", "Series Book 6: Title", "Series #06 - Title", "Title (Series, #6)").
 * It never changes library identity and never rewrites an offer; callers keep the original books.
 *
 * Decoration is only stripped when the series name is known (from either book's series metadata) or the
 * label is an explicit bracketed "(Series, #N)". Numbered title variants must retain the same number.
 * Series-only titles require matching series and volume on both sides. ABB author spelling variations
 * additionally require the same work title, series, and volume. Unknown authors, conflicting volumes
 * and bundles never match through these relaxed paths.
 */
fun sameDetailWork(seed: CatalogBook, candidate: CatalogBook): Boolean {
    abbComparisonBook(seed, candidate)?.let { return sameDetailWork(it.copy(abbEvidence = null), candidate) }
    abbComparisonBook(candidate, seed)?.let { return sameDetailWork(seed, it.copy(abbEvidence = null)) }
    val seedKey = catalogWorkKey(seed)
    if (seedKey == catalogWorkKey(candidate)) return true
    if (!seedKey.startsWith("work:") || looksLikeBundle(seed.title) || looksLikeBundle(candidate.title)) return false

    val rawA = comparisonDetailTitle(seed)
    val rawB = comparisonDetailTitle(candidate)
    val explicit = listOf(rawA, rawB).mapNotNull { bracketed.matchEntire(it)?.groupValues?.get(2) }
    val known = (listOfNotNull(seed.series, candidate.series).map(SearchRanking::seriesName) + explicit).filter { it.isNotBlank() }
        .map(::seriesIdentity).toSet()
    if (known.size > 1) return false
    val titleA = comparisonKnownSuffix(rawA, known)
    val titleB = comparisonKnownSuffix(rawB, known)
    // A bare title needs a matching metadata volume, except for explicit Book 1.
    val numberedA = numberedTitle.matchEntire(titleA)
    val numberedB = numberedTitle.matchEntire(titleB)
    val numberedPair = numberedA != null && numberedB != null &&
        (labelledNumber.containsMatchIn(titleA) || labelledNumber.containsMatchIn(titleB))
    fun supportedSuffix(numbered: MatchResult?, title: String, other: CatalogBook): Boolean {
        val volume = numbered?.groupValues?.get(2)?.toDouble() ?: return false
        return labelledNumber.containsMatchIn(title) &&
            (volume == 1.0 || volume == SearchRanking.seriesPosition(other.series))
    }
    val suffixA = numberedB == null && supportedSuffix(numberedA, titleA, candidate)
    val suffixB = numberedA == null && supportedSuffix(numberedB, titleB, seed)
    val decodedA = decode(titleA, known)
    val decodedB = decode(titleB, known)
    fun decodeNumberedCore(numbered: MatchResult): Decoded {
        val core = decode(numbered.groupValues[1], known)
        val volume = numbered.groupValues[2].toDouble()
        return Decoded(core.core, volume, core.series, core.seriesOnly,
            core.conflict || (core.volume != null && core.volume != volume))
    }
    val a = if (decodedA.volume != null) decodedA else if (numberedPair || suffixA)
        decodeNumberedCore(numberedA!!) else decodedA
    val b = if (decodedB.volume != null) decodedB else if (numberedPair || suffixB)
        decodeNumberedCore(numberedB!!) else decodedB
    if (a.conflict || b.conflict) return false
    val decoratedSeries = setOfNotNull(a.series, b.series).map(::seriesIdentity).toSet()
    if ((known + decoratedSeries).size > 1) return false

    val volumes = listOfNotNull(a.volume, b.volume, SearchRanking.seriesPosition(seed.series), SearchRanking.seriesPosition(candidate.series)).distinct()
    if (volumes.size > 1) return false

    val seriesA = a.series ?: seed.series?.let(SearchRanking::seriesName)
    val seriesB = b.series ?: candidate.series?.let(SearchRanking::seriesName)
    val volumeA = a.volume ?: SearchRanking.seriesPosition(seed.series)
    val volumeB = b.volume ?: SearchRanking.seriesPosition(candidate.series)
    val corroboratedSeries = !seriesA.isNullOrBlank() && !seriesB.isNullOrBlank() &&
        seriesIdentity(seriesA) == seriesIdentity(seriesB) && volumeA != null && volumeA > 0 && volumeA == volumeB
    if ((a.seriesOnly || b.seriesOnly) && !corroboratedSeries) return false
    // An unnumbered series title cannot stand in for a later volume just because
    // stripping the other title's number leaves that same series name.
    if (seriesIdentity(a.core) in known && seriesIdentity(b.core) in known &&
        (volumeA ?: 1.0) != (volumeB ?: 1.0)) return false
    val keyA = catalogWorkKey(seed.copy(title = if (a.seriesOnly) b.core else a.core))
    val keyB = catalogWorkKey(candidate.copy(title = if (b.seriesOnly) a.core else b.core))
    if (!keyA.startsWith("work:") || !keyB.startsWith("work:")) return false
    if (keyA.substringBefore('|') != keyB.substringBefore('|')) return false
    // Some sources credit only the primary author or pen name. Accept a complete subset,
    // not arbitrary overlap (A+B and A+C), without changing catalog/library identity.
    val authorsA = keyA.substringAfter('|').split(',').toSet()
    val authorsB = keyB.substringAfter('|').split(',').toSet()
    val unknown = setOf("unknown", "unknownauthor", "various", "variousauthors", "anonymous")
    if (authorsA.any { it in unknown } || authorsB.any { it in unknown }) return false
    if (authorsA.containsAll(authorsB) || authorsB.containsAll(authorsA)) return true
    // ABB contributor typos need independent title + series + volume evidence. Never
    // apply fuzzy author matching to a series-only title or to catalog/library identity.
    if (!corroboratedSeries || a.seriesOnly || b.seriesOnly ||
        (seed.sourceId != "audiobookbay" && candidate.sourceId != "audiobookbay")) return false
    val namesA = detailAuthors(seed.author)
    val namesB = detailAuthors(candidate.author)
    fun subset(left: Set<String>, right: Set<String>) = left.all { x -> right.any { y -> sameContributorWithTypo(x, y) } }
    return subset(namesA, namesB) || subset(namesB, namesA)
}

/** Title to search other sources with: the work title without a recognised series decoration. */
fun detailSearchTitle(book: CatalogBook): String {
    val known = listOfNotNull(book.series).map(SearchRanking::seriesName).filter { it.isNotBlank() }.map(::seriesIdentity).toSet()
    val searchable = withoutGenreSubtitle(normalizedDetailTitle(book.title))
    val decoded = decode(searchable, known)
    val numericTitle = numberedTitle.matchEntire(searchable)
    val numberedSeriesTitle = numericTitle != null && seriesIdentity(numericTitle.groupValues[1]) in known
    if (decoded.series != null && decoded.volume != null &&
        (genericBook.matches(searchable.substringAfterLast(':').trim()) ||
            (decoded.volume > 1 && seriesIdentity(decoded.core) in known && !numberedSeriesTitle)))
        return "${SearchRanking.seriesName(book.series).ifBlank { decoded.series }} ${volumeLabel(decoded.volume)}"
    return if (decoded.seriesOnly || numberedSeriesTitle) searchable else decoded.core.ifBlank { searchable }
}

// Remove only a complete marketing suffix; meaningful subtitles remain part of the work.
private val genreSubtitle = Regex("^(?:an?\\s+)?(?:(?:[\\p{L}-]+)\\s+){0,3}litrpg(?:\\s+(?:adventure|fantasy|novel|series|story))?$", RegexOption.IGNORE_CASE)
internal fun isGenreOnlyTitle(title: String): Boolean = genreSubtitle.matches(MetadataText.line(title))
private val genreBrackets = Regex("[(\\[]([^()\\[\\]]+)[)\\]]")
private val genreSeparator = Regex(":|\\s+[–—-]\\s+")
private val genericBook = Regex("^(?:book|volume|vol\\.?)\\s+(\\d+(?:\\.\\d+)?)$", RegexOption.IGNORE_CASE)
private fun volumeLabel(volume: Double) = if (volume % 1.0 == 0.0) volume.toInt().toString() else volume.toString()

/** One source-specific fallback after an unsuccessful automatic ABB lookup. */
fun detailAbbAlternateQuery(book: CatalogBook): String? {
    val series = SearchRanking.seriesName(book.series).takeIf { it.isNotBlank() } ?: return null
    val volume = SearchRanking.seriesPosition(book.series)?.takeIf { it > 0 } ?: return null
    val query = "$series ${volumeLabel(volume)}"
    return query.takeIf { SearchRanking.normalize(it) != SearchRanking.normalize(detailSearchTitle(book)) }
}

private fun withoutGenreSubtitle(title: String): String {
    val plain = genreBrackets.replace(title) { match ->
        if (genreSubtitle.matches(match.groupValues[1].trim())) "" else match.value
    }.trim()
    val split = genreSeparator.findAll(plain).lastOrNull() ?: return plain
    val subtitle = plain.substring(split.range.last + 1).trim()
    return if (genreSubtitle.matches(subtitle)) plain.substring(0, split.range.first).trim() else plain
}

// Comparison-only: keep the successful primary/alternate search queries unchanged.
private fun comparisonDetailTitle(book: CatalogBook): String {
    val title = normalizedDetailTitle(book.title)
    val suffix = numberedTitle.matchEntire(title.substringAfterLast(':').trim()) ?: return title
    if (!labelledNumber.containsMatchIn(suffix.value)) return title
    val head = title.substringBeforeLast(':', "")
    val series = SearchRanking.seriesName(book.series)
    val volume = SearchRanking.seriesPosition(book.series) ?: return title
    if (':' !in head || series.isBlank() || suffix.groupValues[2].toDouble() != volume ||
        seriesIdentity(head.substringAfterLast(':')) != seriesIdentity(series)) return title
    val core = head.substringBeforeLast(':').trim()
    if (seriesIdentity(suffix.groupValues[1]) != seriesIdentity(core.substringBefore(':'))) return title
    return "$core: $series, Book ${volumeLabel(volume)}"
}

private val comparisonSuffixSeparator = Regex("[,\\s]+")
private fun comparisonKnownSuffix(title: String, knownSeries: Set<String>): String {
    // These already have an authoritative decoder. A leading article belongs to
    // the series title, rather than becoming a one-word work before its suffix.
    if (bracketed.matches(title)) return title
    val whole = numberedTitle.matchEntire(title)
    if (whole != null && seriesIdentity(whole.groupValues[1]) in knownSeries) return title
    for (separator in comparisonSuffixSeparator.findAll(title)) {
        val suffix = numberedTitle.matchEntire(title.substring(separator.range.last + 1).trim()) ?: continue
        if (!labelledNumber.containsMatchIn(suffix.value) || seriesIdentity(suffix.groupValues[1]) !in knownSeries) continue
        val core = title.substring(0, separator.range.first).trim()
        if (core.isNotEmpty() && core.last() !in ":–—-") return "$core: ${suffix.value}"
    }
    return title
}

private class Decoded(val core: String, val volume: Double?, val series: String?, val seriesOnly: Boolean = false, val conflict: Boolean = false)

private fun sameContributorWithTypo(a: String, b: String): Boolean {
    if (a.replace(" ", "") == b.replace(" ", "")) return true
    val left = a.split(' ')
    val right = b.split(' ')
    if (left.size < 2 || left.size != right.size || left.drop(1) != right.drop(1) || left.last().length < 4) return false
    val first = left.first()
    val second = right.first()
    if (minOf(first.length, second.length) < 3 || kotlin.math.abs(first.length - second.length) > 1) return false
    if (first.length == second.length) return first.indices.count { first[it] != second[it] } == 1
    val shorter = if (first.length < second.length) first else second
    val longer = if (first.length > second.length) first else second
    return longer.indices.any { longer.removeRange(it, it + 1) == shorter }
}

private const val NUM = "(\\d+(?:\\.\\d+)?)"
private const val LABEL = "(?:(?:book|vol(?:ume)?\\.?)\\s*|#\\s*)"
private val numberedTitle = Regex("^(.+?)[\\s,]+(?:$LABEL)?$NUM$", RegexOption.IGNORE_CASE)
private val labelledNumber = Regex("[\\s,]+$LABEL$NUM$", RegexOption.IGNORE_CASE)
private val finalBookNote = Regex("\\s*\\[(?:the\\s+)?final\\s+book\\]\\s*\\[?\\s*$", RegexOption.IGNORE_CASE)
private val romanBook = Regex("(\\b(?:book|volume|vol\\.?)\\s+)([IVXLCDM]+)(?=\\s|[,):]|$)", RegexOption.IGNORE_CASE)
private val wordBook = Regex("(\\b(?:book|volume|vol\\.?)\\s+)(one|two|three|four|five|six|seven|eight|nine|ten)(?=\\s|[,):]|$)", RegexOption.IGNORE_CASE)
private val canonicalRoman = Regex("M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})")
private val repeatedNumberedTitle = Regex("^(.+?)[\\s,]+$LABEL$NUM\\s+(.+?)[\\s,]+$LABEL$NUM$", RegexOption.IGNORE_CASE)

/** Normalize explicit volume labels, never Roman-looking words elsewhere in a title. */
private fun normalizedDetailTitle(raw: String): String {
    val wordNumbers = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")
    val numbered = wordBook.replace(MetadataText.line(raw).replace(finalBookNote, "")) { match ->
        match.groupValues[1] + (wordNumbers.indexOf(match.groupValues[2].lowercase()) + 1)
    }
    val title = romanBook.replace(SearchRanking.stripAnnotations(numbered)) { match ->
        val roman = match.groupValues[2].uppercase()
        if (!canonicalRoman.matches(roman)) match.value else {
            val values = mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100, 'D' to 500, 'M' to 1000)
            val number = roman.indices.sumOf { i ->
                val value = values.getValue(roman[i])
                if (i + 1 < roman.length && value < values.getValue(roman[i + 1])) -value else value
            }
            match.groupValues[1] + number
        }
    }
    repeatedNumberedTitle.matchEntire(title)?.let { m ->
        val core = m.groupValues[1].trim()
        val repeated = m.groupValues[3].trim()
        // ABB can concatenate the book title with its series label. Require identical
        // volume numbers and an exact repeated name (or the title's colon-delimited name).
        if (m.groupValues[2].toDouble() == m.groupValues[4].toDouble() &&
            (seriesIdentity(core) == seriesIdentity(repeated) ||
                (':' in core && seriesIdentity(core.substringBefore(':')) == seriesIdentity(repeated))))
            return "$core, Book ${m.groupValues[2]}"
    }
    return title
}

private val titleSeriesSeparator = Regex("[:–-]\\s+")
private val seriesBookThenTitle = Regex("^(.+?)[\\s,]+(?:book|vol(?:ume)?\\.?)\\s*$NUM\\s*[:\\-–]\\s*(.+)$", RegexOption.IGNORE_CASE)
private val seriesHashThenTitle = Regex("^(.+?)\\s*#\\s*$NUM\\s*[:\\-–]\\s*(.+)$", RegexOption.IGNORE_CASE)
private val bracketed = Regex("^(.+?)\\s*[(\\[]\\s*(.+?)[\\s,]*$LABEL\\s*$NUM\\s*[)\\]]$", RegexOption.IGNORE_CASE)
private val bundle = Regex(
    "\\b(omnibus|collections?|box(?:ed)?\\s*set|boxset|bundle|complete\\s+(?:series|saga|collection)|trilogy|duology|quartet|anthology|" +
        "(?:books?|vol(?:ume)?s?\\.?|#)\\s*\\d+\\s*(?:[-–&,]|to|and)\\s*\\d+|\\d+\\s*[-–]\\s*\\d+|\\d+\\s+(?:books|novels|novellas|volumes))\\b|#\\s*\\d+\\s*[-–&]\\s*\\d+",
    RegexOption.IGNORE_CASE,
)

internal fun looksLikeBundle(title: String) = bundle.containsMatchIn(MetadataText.line(title))

private fun seriesIdentity(name: String) = SearchRanking.withoutLeadingArticle(SearchRanking.normalize(name))

private fun decode(rawTitle: String, knownSeries: Set<String>): Decoded {
    val title = SearchRanking.stripAnnotations(withoutGenreSubtitle(rawTitle))
    fun known(series: String) = seriesIdentity(series) in knownSeries
    fun decorated(core: String, volume: Double, series: String): Decoded {
        // ABB can repeat the series inside its numbered prefix. Decode that smaller
        // title as well, but retain every independent volume/series constraint.
        val inner = decode(core, knownSeries)
        val conflict = inner.conflict || (inner.volume != null && inner.volume != volume) ||
            (inner.series != null && seriesIdentity(inner.series) != seriesIdentity(series))
        return Decoded(inner.core, volume, series, inner.seriesOnly, conflict)
    }
    bracketed.matchEntire(title)?.let { m ->
        val series = m.groupValues[2].trim()
        if (series.isNotEmpty() && SearchRanking.normalize(series).isNotEmpty()) return decorated(m.groupValues[1].trim(), m.groupValues[3].toDouble(), series)
    }
    seriesBookThenTitle.matchEntire(title)?.let { m ->
        if (known(m.groupValues[1])) return decorated(m.groupValues[3].trim(), m.groupValues[2].toDouble(), m.groupValues[1].trim())
    }
    seriesHashThenTitle.matchEntire(title)?.let { m ->
        if (known(m.groupValues[1])) return decorated(m.groupValues[3].trim(), m.groupValues[2].toDouble(), m.groupValues[1].trim())
    }
    // Try each separator: a work can itself contain a colon before its known
    // series suffix ("Title: genre promise: Series, Book N").
    for (separator in titleSeriesSeparator.findAll(title)) {
        val suffix = numberedTitle.matchEntire(title.substring(separator.range.last + 1).trim()) ?: continue
        val series = suffix.groupValues[1].trim()
        if (known(series)) return decorated(title.substring(0, separator.range.first).trim(), suffix.groupValues[2].toDouble(), series)
    }
    numberedTitle.matchEntire(title)?.let { m ->
        if (known(m.groupValues[1]))
            // A bare numeral remains part of a work title ("Series 2"). Only an
            // explicit Book/# label is a series-only placeholder that may borrow
            // the other side's title after series and volume corroboration.
            return Decoded(m.groupValues[1].trim(), m.groupValues[2].toDouble(), m.groupValues[1].trim(),
                seriesOnly = labelledNumber.containsMatchIn(title))
    }
    // Audible can prefix the known series without repeating its volume, while ABB
    // uses "Series Book N - Title". Metadata still supplies the volume evidence.
    if (':' in title) {
        val series = title.substringBefore(':').trim()
        val core = title.substringAfter(':').trim()
        if (known(series) && core.isNotEmpty()) {
            genericBook.matchEntire(core)?.let { return Decoded(series, it.groupValues[1].toDouble(), series, seriesOnly = true) }
            return Decoded(core, null, series)
        }
    }
    return Decoded(title, null, null)
}

private fun detailAuthors(author: String): Set<String> =
    MetadataText.line(author, MetadataText.MAX_AUTHOR).split(Regex("\\s*(?:,|&|\\band\\b|;)\\s*", RegexOption.IGNORE_CASE))
        .map(SearchRanking::normalize).filter { it.isNotEmpty() }.toSet()
