package app.mybooks.data

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.SearchRanking
import app.mybooks.sources.catalogWorkKey
import app.mybooks.sources.sameDetailWork

private val libraryBundle = Regex("\\b(?:omnibus|bundle|anthology|boxset|boxed?\\s+set|complete\\s+series|books\\s+\\d+\\s*[-–&]\\s*\\d+)\\b", RegexOption.IGNORE_CASE)
private val abridgedRecording = Regex("\\babridged\\b", RegexOption.IGNORE_CASE)
private val unabridgedRecording = Regex("\\bunabridged\\b", RegexOption.IGNORE_CASE)
private val audibleSources = setOf("audible", "audible.owned")
private val explicitSeriesSuffix = Regex("^(.+),\\s*(?:Book|Volume)\\s+(\\d+(?:\\.\\d+)?)$", RegexOption.IGNORE_CASE)
private fun Book.identityCatalog(): CatalogBook {
    val suffix = title.substringAfterLast(':', "").trim()
    val embedded = explicitSeriesSuffix.matchEntire(suffix)?.let { "${it.groupValues[1]} #${it.groupValues[2]}" }
    return CatalogBook(sourceId.orEmpty(), sourceBookId ?: id, title, author, series = series ?: embedded)
}
private fun Book.isAudibleIdentity() = sourceId in audibleSources
private fun Book.isAbbIdentity() = sourceId == "audiobookbay"
private fun Book.hasAcquisition() = tracks.isNotEmpty() || acquisitionUri != null || acquisitionId != null

/** This narrow alias is for an Audible save followed by the matching ABB offer, not edition deduplication. */
internal fun sameSavedDownloadWork(a: Book, b: Book): Boolean {
    if (!((a.isAudibleIdentity() && b.isAbbIdentity()) || (b.isAudibleIdentity() && a.isAbbIdentity()))) return false
    if (libraryBundle.containsMatchIn(a.title) || libraryBundle.containsMatchIn(b.title)) return false
    if ((abridgedRecording.containsMatchIn(a.title) && unabridgedRecording.containsMatchIn(b.title)) ||
        (abridgedRecording.containsMatchIn(b.title) && unabridgedRecording.containsMatchIn(a.title))) return false
    val left = a.identityCatalog()
    val right = b.identityCatalog()
    val leftKey = catalogWorkKey(left)
    val rightKey = catalogWorkKey(right)
    if (!leftKey.startsWith("work:") || !rightKey.startsWith("work:") ||
        leftKey.substringAfter('|') != rightKey.substringAfter('|')) return false
    val volumes = listOfNotNull(SearchRanking.seriesPosition(left.series), SearchRanking.seriesPosition(right.series)).distinct()
    if (volumes.size > 1) return false
    if (!a.narrator.isNullOrBlank() && !b.narrator.isNullOrBlank() &&
        SearchRanking.normalize(a.narrator) != SearchRanking.normalize(b.narrator)) return false
    return sameDetailWork(left, right)
}

/** Never replace an existing recording with a different provider's audio. Ambiguity leaves separate rows. */
internal fun matchingSavedDownloadBook(books: List<Book>, incoming: Book): Book? =
    if (!incoming.isAbbIdentity()) null else books.filter { !it.hasAcquisition() && sameSavedDownloadWork(it, incoming) }.singleOrNull()

/**
 * Old duplicate rows remain stored so bookmarks, history and queued references keep their original IDs.
 * Only a mutually unique metadata-save/recording pair is presented as one listener item.
 */
private fun identityPairs(books: List<Book>): List<Pair<Book, Book>> {
    if (books.none { it.isAbbIdentity() }) return emptyList()
    fun author(book: Book) = catalogWorkKey(book.identityCatalog()).takeIf { it.startsWith("work:") }?.substringAfter('|')
    val audible = books.filter { it.isAudibleIdentity() }.groupBy(::author)
    val abb = books.filter { it.isAbbIdentity() }.groupBy(::author)
    val matches = mutableMapOf<String, MutableList<Book>>()
    audible.forEach { (key, saved) ->
        if (key == null) return@forEach
        val releases = abb[key] ?: return@forEach
        saved.forEach { a -> releases.forEach { b ->
            if (!(a.hasAcquisition() && b.hasAcquisition()) && sameSavedDownloadWork(a, b)) {
                matches.getOrPut(a.id) { mutableListOf() } += b
                matches.getOrPut(b.id) { mutableListOf() } += a
            }
        } }
    }
    return books.filter { it.isAudibleIdentity() }.mapNotNull { a ->
        val b = matches[a.id]?.singleOrNull() ?: return@mapNotNull null
        if (matches[b.id]?.singleOrNull()?.id == a.id) a to b else null
    }
}

internal fun libraryIdentityPresentation(books: List<Book>): List<Book> {
    val hidden = mutableSetOf<String>()
    val replacements = mutableMapOf<String, Book>()
    identityPairs(books).forEach { (a, b) ->
        val survivor = when { a.hasAcquisition() -> a; b.hasAcquisition() -> b; a.isReadStatusOnly && !b.isReadStatusOnly -> b; else -> a }
        val saved = if (survivor.id == a.id) b else a
        replacements[survivor.id] = survivor.copy(
            coverUrl = survivor.coverUrl ?: saved.coverUrl,
            description = survivor.description.ifBlank { saved.description },
            series = survivor.series ?: saved.series,
            finished = survivor.finished || saved.finished,
        )
        hidden += saved.id
    }
    return books.filterNot { it.id in hidden }.map { replacements[it.id] ?: it }
}

/** Expand either retained ID to its mutually unique pair for explicit library-wide mutations. */
internal fun libraryIdentityMemberIds(books: List<Book>, ids: Set<String>): Set<String> = ids +
    identityPairs(books).filter { (a, b) -> a.id in ids || b.id in ids }.flatMap { (a, b) -> listOf(a.id, b.id) }

/** Compute legacy alias links once for a whole membership projection. */
internal fun libraryIdentityAliases(books: List<Book>): Map<String, String> = buildMap {
    identityPairs(books).forEach { (a, b) -> put(a.id, b.id); put(b.id, a.id) }
}
