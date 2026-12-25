package app.mybooks.sources

/**
 * Presentation-only clustering of one series' offers into works: one cluster per book.
 * Starts from [catalogWorkKey] groups and merges only on confident evidence (see rules in the body).
 * Never changes library identity; bundles, conflicting positions and different core titles never merge.
 * Output is deterministic: clusters and their members keep first-seen input order.
 */
fun seriesWorkClusters(books: List<CatalogBook>, seriesName: String): List<List<CatalogBook>> {
    val seriesWords = SearchRanking.withoutLeadingArticle(SearchRanking.normalize(seriesName))
    val clusters = books.groupBy { catalogWorkKey(it) to SearchRanking.seriesPosition(it.series) }.values.toList()
    val firstIndex = HashMap<CatalogBook, Int>(books.size * 2)
    books.forEachIndexed { index, book -> firstIndex.getOrPut(book) { index } }
    fun indexOf(book: CatalogBook) = firstIndex.getValue(book)

    class Info(val members: List<CatalogBook>) {
        val bundle = members.any { looksLikeBundle(it.title) }
        val positions = members.mapNotNull { SearchRanking.seriesPosition(it.series) }.toSet()
        val cores = members.map { coreTitle(it.title, seriesWords) }.filter { it.isNotEmpty() }.toSet()
        val authors = members.map { creditWords(it.author) }
    }
    fun authorsCompatible(a: Info, b: Info) = a.authors.any { x -> b.authors.any { y ->
        x.isNotEmpty() && y.isNotEmpty() && (x.containsAll(y) || y.containsAll(x))
    } }
    fun eligible(a: Info, b: Info) = !a.bundle && !b.bundle && (a.positions + b.positions).size <= 1 && authorsCompatible(a, b)
    fun rule(a: Info, b: Info, positionedPerCore: Map<String, Int>): Boolean {
        if (!eligible(a, b)) return false
        if (a.members.any { x -> b.members.any { y -> sameDetailWork(x, y) } }) return true
        val posA = a.positions.isNotEmpty()
        val posB = b.positions.isNotEmpty()
        if (posA && posB) return a.cores.any { x -> b.cores.any { y -> compatibleCores(x, y) } }
        if (posA != posB) {
            val core = a.cores.firstOrNull { it in b.cores } ?: return false
            return positionedPerCore[core] == 1
        }
        return false
    }
    fun positionedPerCore(infos: List<Info>): Map<String, Int> {
        val counts = HashMap<String, Int>()
        for (info in infos) if (info.positions.isNotEmpty() && !info.bundle) for (core in info.cores) counts[core] = (counts[core] ?: 0) + 1
        return counts
    }
    // Resolve named works first. Generic series/genre aliases must never bridge competing names.
    val aliases = clusters.filter { group -> group.all { isSeriesWorkAlias(it, seriesName) } }
    val infos = clusters.filterNot { it in aliases }.mapTo(ArrayList(), ::Info)
    var counts = positionedPerCore(infos)
    var i = 0
    while (i < infos.size) {
        var merged = false
        for (j in i + 1 until infos.size) {
            if (rule(infos[i], infos[j], counts)) {
                val union = (infos[i].members + infos[j].members).sortedBy(::indexOf)
                infos[i] = Info(union)
                infos.removeAt(j)
                counts = positionedPerCore(infos)
                merged = true
                break
            }
        }
        // Slots stay ordered by first member, so rescanning from 0 after a merge matches the old fixpoint order;
        // only the rejected-pair rebuild work is gone.
        i = if (merged) 0 else i + 1
    }
    val resolved = infos.map { it.members }.toMutableList()
    for (alias in aliases) {
        val positions = alias.mapNotNull { SearchRanking.seriesPosition(it.series) }.toSet()
        val destinations = if (positions.size <= 1 && alias.none { looksLikeBundle(it.title) }) {
            infos.indices.filter { index ->
                val named = infos[index]
                !named.bundle && named.cores.isNotEmpty() && named.positions.size == 1 && named.positions.single() > 0 &&
                    (positions.isEmpty() || positions == named.positions) && alias.all { item ->
                    val author = creditWords(item.author)
                    val knownSeries = seriesWords.isNotEmpty() &&
                        SearchRanking.withoutLeadingArticle(SearchRanking.normalize(SearchRanking.seriesName(item.series.orEmpty()))) == seriesWords
                    val explicit = knownSeries && SearchRanking.seriesPosition(item.series) == named.positions.single() &&
                        author.isNotEmpty() && named.members.any { creditWords(it.author) == author }
                    explicit || named.members.any { verifiedAbbReference(item, it) }
                }
            }
        } else emptyList()
        if (destinations.size == 1) {
            val index = destinations.single()
            resolved[index] = (resolved[index] + alias).sortedBy(::indexOf)
        } else resolved += alias
    }
    // Unmatched aliases can still describe the same volume when their own metadata
    // agrees. Never let them bridge competing named works at that position.
    val (remainingAliases, nonAliases) = resolved.partition { group -> group.all { isSeriesWorkAlias(it, seriesName) } }
    val namedWorks = nonAliases.map(::Info).filter { !it.bundle && it.cores.isNotEmpty() }
    val ambiguousPositions = namedWorks.groupBy { it.positions.singleOrNull() }
        .filter { (position, works) -> position != null && position > 0 && works.size > 1 }
        .keys.filterNotNull().toSet()
    val aliasInfos = remainingAliases.map(::Info).toMutableList()
    var aliasIndex = 0
    while (aliasIndex < aliasInfos.size) {
        val current = aliasInfos[aliasIndex]
        val position = current.positions.singleOrNull()
        var merged = false
        if (!current.bundle && position != null && position > 0 && position !in ambiguousPositions) {
            for (otherIndex in aliasIndex + 1 until aliasInfos.size) {
                val other = aliasInfos[otherIndex]
                if (other.bundle || other.positions != setOf(position) || !authorsCompatible(current, other)) continue
                val explicitSeriesMatch = seriesWords.isNotEmpty() && (current.members + other.members).all { item ->
                    SearchRanking.withoutLeadingArticle(
                        SearchRanking.normalize(SearchRanking.seriesName(item.series.orEmpty()))
                    ) == seriesWords && SearchRanking.seriesPosition(item.series) == position
                }
                val verifiedReference = current.members.any { left ->
                    other.members.any { right -> verifiedAbbReference(left, right) || verifiedAbbReference(right, left) }
                }
                if (!explicitSeriesMatch && !verifiedReference) continue
                aliasInfos[aliasIndex] = Info((current.members + other.members).sortedBy(::indexOf))
                aliasInfos.removeAt(otherIndex)
                merged = true
                break
            }
        }
        if (!merged) aliasIndex++
    }
    val final = nonAliases + aliasInfos.map { it.members }
    return final.sortedBy { indexOf(it.first()) }
}

private fun compatibleCores(a: String, b: String): Boolean {
    if (a == b) return true
    val x = a.split(' ')
    val y = b.split(' ')
    val (short, long) = if (x.size <= y.size) x to y else y to x
    return short.isNotEmpty() && long.take(short.size) == short
}

private const val NUMBER = "(?:\\d+(?:\\.\\d+)?|one|two|three|four|five|six|seven|eight|nine|ten)"
private val positionLabel = Regex("(?:\\b(?:book|vol(?:ume)?\\.?|part)\\s*$NUMBER\\b|#\\s*\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE)
private val leadingNumber = Regex("^\\s*\\d+(?:\\.\\d+)?\\s*[.):]\\s+")
private val bracketPiece = Regex("\\s*[(\\[]([^)\\]]*)[)\\]]")
private val subtitleSplit = Regex("\\s*:\\s*|\\s+[-–—]\\s+")

/** Normalized title without annotations, series name, position labels, subtitle or leading article. */
internal fun coreTitle(title: String, seriesWords: String): String {
    fun dropSeries(text: String): String {
        if (seriesWords.isEmpty()) return text
        val padded = " $text "
        return padded.replace(" $seriesWords ", " ").trim()
    }
    val unbracketed = SearchRanking.stripAnnotations(title).replace(bracketPiece) { m ->
        val inner = SearchRanking.normalize(m.groupValues[1])
        if (positionLabel.containsMatchIn(m.groupValues[1]) || (seriesWords.isNotEmpty() && " $inner ".contains(" $seriesWords "))) "" else m.value
    }
    val pieces = unbracketed.split(subtitleSplit).map { raw ->
        val label = SearchRanking.normalize(positionLabel.replace(leadingNumber.replace(raw, ""), " "))
        dropSeries(label).split(' ').filter { it.isNotEmpty() }.joinToString(" ").takeUnless { it.all { c -> c.isDigit() || c == ' ' } } ?: ""
    }
    val core = pieces.firstOrNull { it.isNotEmpty() } ?: return ""
    return SearchRanking.withoutLeadingArticle(core)
}

private val creditSplit = Regex("\\s*(?:[;&,]|\\band\\b)\\s*", RegexOption.IGNORE_CASE)
private val roleCredit = Regex("(?:[-–—:]\\s*|[(\\[]\\s*)(?:translators?|narrators?|readers?|editors?|illustrators?)\\b", RegexOption.IGNORE_CASE)
private val readBy = Regex("\\b(?:read|narrated|translated|performed) by\\b.*$", RegexOption.IGNORE_CASE)

/** Words of the author credits without narrator/reader roles; "Sanderson, Brandon" equals "Brandon Sanderson". Unknown is empty. */
internal fun creditWords(author: String): Set<String> {
    val words = MetadataText.line(author, MetadataText.MAX_AUTHOR).split(creditSplit).filterNot { roleCredit.containsMatchIn(it) }
        .map { SearchRanking.normalize(withoutAuthorSuffix(readBy.replace(it, ""))) }
        .flatMap { it.split(' ') }.filter { it.isNotEmpty() }.toSet()
    return if (words.isEmpty() || words == setOf("unknown", "author") || words == setOf("unknown")) emptySet() else words
}


/** A generic label can represent a recording, but does not establish a distinct named work. */
fun isSeriesWorkAlias(book: CatalogBook, seriesName: String): Boolean {
    val words = SearchRanking.withoutLeadingArticle(SearchRanking.normalize(seriesName))
    val titleWords = SearchRanking.withoutLeadingArticle(SearchRanking.normalize(book.title))
    val namesSeries = words.isNotEmpty() && " $titleWords ".contains(" $words ")
    return namesSeries && coreTitle(book.title, words).isEmpty() || isGenreOnlyTitle(book.title)
}

/** A candidate that can anchor recording aliases; bundles cannot establish one volume. */
fun isNamedSeriesWork(book: CatalogBook, seriesName: String): Boolean =
    !isSeriesWorkAlias(book, seriesName) && !looksLikeBundle(book.title) &&
        coreTitle(book.title, SearchRanking.withoutLeadingArticle(SearchRanking.normalize(seriesName))).isNotEmpty()

/** Row label only: offers keep their exact title and recording-specific metadata. */
fun seriesWorkDisplayTitle(editions: List<CatalogBook>, seriesName: String): String {
    val named = editions.filter { isNamedSeriesWork(it, seriesName) }
    val preferred = groupSeriesEditions(named).firstOrNull()?.preferred
    return preferred?.let(::detailSearchTitle)?.takeIf { it.isNotBlank() }
        ?: editions.filter { isSeriesWorkAlias(it, seriesName) }
            .minWithOrNull(compareBy<CatalogBook>(
                { isGenreOnlyTitle(it.title) },
                { aliasTitleSeriesMentions(it.title, seriesName).let { m -> if (m == 0) Int.MAX_VALUE else m } },
                { SearchRanking.normalize(it.title).length },
            ))
            ?.title
        ?: editions.firstOrNull()?.title.orEmpty()
}

private fun aliasTitleSeriesMentions(title: String, seriesName: String): Int {
    val seriesWords = SearchRanking.withoutLeadingArticle(SearchRanking.normalize(seriesName))
    val titleWords = " ${SearchRanking.withoutLeadingArticle(SearchRanking.normalize(title))} "
    if (seriesWords.isEmpty()) return 0
    val needle = " $seriesWords "
    var count = 0
    var from = 0
    while (true) {
        val at = titleWords.indexOf(needle, from)
        if (at < 0) return count
        count++
        from = at + needle.length - 1
    }
}
