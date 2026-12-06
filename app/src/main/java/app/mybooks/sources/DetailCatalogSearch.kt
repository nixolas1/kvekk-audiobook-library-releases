package app.mybooks.sources

import app.mybooks.sources.soulseek.SoulseekGrouping
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Peer file paths match best on "Title Author" without marketing/edition subtitles. */
internal fun soulseekDetailQuery(seed: CatalogBook): String {
    val head = seed.title.substringBefore(':').trim()
    val subtitle = seed.title.substringAfter(':', "").trim()
    val numberedSuffix = Regex("(?:,?\\s+(?:book|volume|vol\\.?)\\s+|\\s*#)\\d+(?:\\.\\d+)?$", RegexOption.IGNORE_CASE)
    val prefix = numberedSuffix.replace(head, "").trim()
    val knownSeries = SearchRanking.normalize(SearchRanking.seriesName(seed.series))
    val seriesPrefix = knownSeries.isNotBlank() && SearchRanking.normalize(prefix) == knownSeries
    val marketing = Regex("^(?:an?\\s+)?(?:(?:military\\s+)?science[ -]fiction|(?:[\\p{L}-]+\\s+){0,3}litrpg|fantasy)(?:\\s+(?:adventure|novel|series|story))?$", RegexOption.IGNORE_CASE)
    // Known series prefixes can introduce the actual work, as in
    // "Old Man's War, Book 2: The Ghost Brigades". Only discard a known
    // marketing phrase; never turn a later volume into the series' first book.
    val baseTitle = if (seriesPrefix && subtitle.isNotBlank() && !marketing.matches(subtitle))
        detailSearchTitle(seed).trim() else detailSearchTitle(seed.copy(title = head)).trim()
    val title = numberedSuffix.replace(baseTitle.substringBefore(':').trim(), "").trim().ifBlank { baseTitle }
    val author = seed.author.trim().takeUnless {
        it.isBlank() || it.equals("unknown", ignoreCase = true) || it.equals("unknown author", ignoreCase = true)
    }
    val raw = listOfNotNull(title.takeIf(String::isNotBlank), author).joinToString(" ").ifBlank { seed.title.trim() }
    return SoulseekGrouping.sanitizeSearchQuery(raw).ifBlank { raw }
}

/** Preserve numbered recovery, then make one bounded bare-series ABB search. */
internal suspend fun searchDetailCatalogs(
    seed: CatalogBook,
    abbEnabled: Boolean,
    searchAll: suspend (String) -> CatalogSearchBatch,
    searchAbb: suspend (String) -> CatalogSearchBatch,
    loadDetail: suspend (CatalogBook) -> CatalogBook = { it },
): CatalogSearchBatch {
    val checked = mutableMapOf<String, CatalogBook>()
    var detailBudget = 6
    suspend fun enrich(book: CatalogBook): CatalogBook {
        if (!abbEnabled || book.sourceId != "audiobookbay") return book
        checked[book.id]?.let { return it }
        if (book.abbEvidence != null) return book.also { checked[book.id] = it }
        if (detailBudget-- <= 0) return book
        val detail = try { withTimeoutOrNull(2_000) { loadDetail(book) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        return (detail?.takeIf { it.sourceId == book.sourceId && it.id == book.id && it.title == book.title && it.author == book.author } ?: book)
            .also { checked[book.id] = it }
    }
    val verifiedSeed = enrich(seed)
    val primaryQuery = abbEvidenceSearchQuery(verifiedSeed) ?: detailSearchTitle(seed)
    var batch = searchAll(primaryQuery)
    fun plausible(book: CatalogBook): Boolean {
        if (book.sourceId != "audiobookbay") return false
        if (book.id == seed.id && seed.sourceId == book.sourceId) return true
        if (SearchRanking.normalize(book.author) != SearchRanking.normalize(seed.author)) return false
        val targetVolume = SearchRanking.seriesPosition(seed.series)
        val explicitVolumes = Regex("(?:book|volume|vol)\\s*(\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE)
            .findAll(book.title).map { it.groupValues[1].toDouble() }.toSet()
        if (targetVolume != null && explicitVolumes.any { it != targetVolume }) return false
        val title = SearchRanking.normalize(book.title)
        val series = SearchRanking.normalize(SearchRanking.seriesName(seed.series))
        val work = SearchRanking.normalize(detailSearchTitle(seed))
        return (series.isNotBlank() && (title == series || title.startsWith("$series "))) ||
            title == work || title.startsWith("$work ")
    }
    suspend fun enrichBatch(value: CatalogSearchBatch): CatalogSearchBatch {
        val candidates = value.books.filter { plausible(it) && !sameDetailWork(verifiedSeed, it) }
            .sortedBy { book ->
                val volume = SearchRanking.seriesPosition(seed.series)
                if (volume != null && Regex("(?:book|volume|vol)\\s*${if (volume % 1.0 == 0.0) volume.toInt() else volume}(?![\\d.])", RegexOption.IGNORE_CASE).containsMatchIn(book.title)) 0 else 1
            }
        val enriched = candidates.associate { it.id to enrich(it) }
        val books = value.books.map { enriched[it.id]?.takeIf { _ -> it.sourceId == "audiobookbay" } ?: it }
        return value.copy(books = (listOfNotNull(verifiedSeed.takeIf { it.abbEvidence != null }) + books)
            .distinctBy { it.sourceId to it.id })
    }
    if (!abbEnabled) return batch
    if (seed.sourceId != "audiobookbay" && batch.books.any { it.sourceId == "audiobookbay" && sameDetailWork(seed, it) }) return batch
    batch = enrichBatch(batch)
    fun matched() = batch.books.any { it.sourceId == "audiobookbay" && sameDetailWork(verifiedSeed, it) }
    if ("audiobookbay" in batch.failures || matched()) return batch
    val series = SearchRanking.seriesName(seed.series).takeIf { it.isNotBlank() } ?: return batch
    val queries = listOfNotNull(detailAbbAlternateQuery(seed), series)
        .distinctBy(SearchRanking::normalize).filter { SearchRanking.normalize(it) != SearchRanking.normalize(detailSearchTitle(seed)) }
    for (query in queries) {
        val extra = try { searchAbb(query) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return batch.copy(failures = batch.failures + ("audiobookbay" to "Source unavailable")) }
        batch = enrichBatch(CatalogSearchBatch(
            (batch.books + extra.books.filter { it.sourceId == "audiobookbay" }).distinctBy { it.sourceId to it.id },
            batch.failures + extra.failures.filterKeys { it == "audiobookbay" }, extra.pending,
        ))
        if ("audiobookbay" in batch.failures || matched()) break
    }
    return batch
}
