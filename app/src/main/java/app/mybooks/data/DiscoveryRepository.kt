package app.mybooks.data

import app.mybooks.sources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@kotlinx.serialization.Serializable
data class DiscoveryResult(val books: List<CatalogBook>, val checkedAt: Long = 0, val warning: String? = null)

data class FinishedRatingUndo(val after: DiscoveryFeedback, val previous: DiscoveryFeedback?, val readState: SeriesReadUndo, val cleared: Boolean = false, val changes: List<RatingBookChange> = emptyList())

/** Small durable query cache. Source failures never overwrite previously usable discovery results. */
class DiscoveryRepository(
    private val dao: LibraryDao,
    private val search: suspend (DiscoveryTarget) -> CatalogSearchBatch,
    private val metadata: suspend (DiscoveryTarget) -> List<CatalogBook>,
    private val cacheScope: () -> String = { "" },
    private val canRemoveRatingRecord: (Book) -> Boolean = { false },
    private val recordingDetail: suspend (CatalogBook) -> CatalogBook = { it },
    internal val readRecovery: LibraryReadRecovery = LibraryReadRecovery(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true }
    internal val finishedRatings by lazy { FinishedRatingActions(::persistFinishedRating, ::undoFinishedRating) }
    val feedback = readRecovery.protect(dao.observeFeedback().map { entries -> entries.mapNotNull { e ->
        runCatching { Taste(ratingCatalog(e), e.verdict) }.getOrNull()
    } }.flowOn(Dispatchers.Default))

    suspend fun rate(book: CatalogBook, verdict: String?) {
        require(verdict == null || verdict in setOf("liked", "disliked", "hidden"))
        if (verdict != "hidden") { rateFinished(book, verdict); return }
        // Hiding is not a finished rating. Release any active rating's library contribution first.
        rateFinished(book, null)
        dao.feedback(DiscoveryFeedback(catalogWorkKey(book), json.encodeToString(book.copy(audioUrl = null)), verdict, now()))
    }

    /** Discovery feedback does not claim the listener has finished this book. */
    suspend fun preferLess(book: CatalogBook) {
        dao.feedback(DiscoveryFeedback(catalogWorkKey(book), json.encodeToString(book.copy(audioUrl = null)), "not-for-me", now()))
    }

    internal suspend fun rateFinished(book: CatalogBook, verdict: String?): FinishedRatingUndo {
        require(verdict == null || verdict == "liked" || verdict == "disliked")
        return finishedRatings.assign(book, verdict, dao.feedbackForWork(catalogWorkKey(book))?.verdict)
    }

    private suspend fun persistFinishedRating(book: CatalogBook, verdict: String?): FinishedRatingUndo {
        require(verdict == null || verdict == "liked" || verdict == "disliked")
        val value = DiscoveryFeedback(catalogWorkKey(book), json.encodeToString(book.copy(audioUrl = null)), verdict ?: "cleared", now())
        val previous = dao.feedbackForWork(value.workKey)
        val removable = ratingOrigin(previous)?.records.orEmpty().filter { it.priorFinished == null }.mapNotNull { origin ->
            dao.book(origin.id)?.takeIf(canRemoveRatingRecord)?.id
        }.toSet()
        return dao.rateFinishedBook(book, value, verdict == null, removable)
    }

    internal suspend fun undoFinishedRating(undo: FinishedRatingUndo) = dao.undoFinishedBookRating(undo, undo.changes.mapNotNull { change -> change.after?.takeIf { change.before == null && canRemoveRatingRecord(it) }?.id }.toSet())

    /** Read every saved target before starting the bounded network queue. */
    suspend fun cached(targets: List<DiscoveryTarget>): Map<String, DiscoveryResult> = withContext(Dispatchers.IO) {
        val scope = cacheScope()
        targets.mapNotNull { target ->
            (readCached(scopedKey(scope, target)) ?: readCached(legacyKey(scope, target)))?.let { target.key to it }
        }.toMap()
    }

    private fun legacyKey(scope: String, target: DiscoveryTarget) = if (scope.isEmpty()) target.key else "$scope:${target.key}"
    private fun scopedKey(scope: String, target: DiscoveryTarget) =
        legacyKey((if (target.kind == "series") "series-alias-v1:" else "") + scope, target)

    private suspend fun readCached(key: String): DiscoveryResult? = dao.discoveryCache(key)?.let {
        runCatching { json.decodeFromString<DiscoveryResult>(it.booksJson) }.getOrNull()
    }

    suspend fun load(target: DiscoveryTarget, force: Boolean = false, onCached: (DiscoveryResult) -> Unit = {}): DiscoveryResult = withContext(Dispatchers.IO) {
        val scope = cacheScope()
        val cacheKey = scopedKey(scope, target)
        val current = readCached(cacheKey)
        val previous = current ?: readCached(legacyKey(scope, target))
        previous?.let(onCached)
        val maxAge = if (previous?.warning == null && previous?.books?.isNotEmpty() == true) 12 * 60 * 60 * 1000L else 15 * 60 * 1000L
        if (!force && current != null && now() - current.checkedAt in 0 until maxAge) return@withContext current
        val batch = coroutineScope {
            val catalogs = async { attempt { search(target) } }
            val details = async { attempt { withTimeoutOrNull(30_000) { metadata(target) } ?: error("Timed out") } }
            catalogs.await() to details.await()
        }
        val catalog = batch.first.getOrNull()
        val details = batch.second.getOrNull()
        val discovered = (catalog?.books.orEmpty() + details.orEmpty()).distinctBy { it.sourceId to it.id }
        val references = discovered.filter { matchesDiscoveryTarget(it, target) }
        val available = if (target.kind == "series") {
            val anchors = references.filter { SearchRanking.seriesPosition(it.series) != null &&
                isNamedSeriesWork(it, target.name) }
            // A few exact ABB pages may corroborate a bare series listing; never crawl all editions.
            val eligible = discovered.filter { book ->
                book.sourceId == "audiobookbay" && book.series.isNullOrBlank() && book.abbEvidence == null &&
                    anchors.any { anchor ->
                        if (!sameSeriesAuthors(book.author, anchor.author)) false
                        else if (isSeriesWorkAlias(book, target.name)) true
                        else {
                            val compact = SearchRanking.normalize(book.title).filter { it.isLetterOrDigit() }
                            val series = discoveryName(target.name).filter { it.isLetterOrDigit() }
                            val positions = Regex("(?i)(?:book|volume|vol)\\s*(\\d+(?:\\.\\d+)?)").findAll(book.title)
                                .mapNotNull { it.groupValues[1].toDoubleOrNull() }.toSet()
                            compact.contains(series) && positions == setOf(SearchRanking.seriesPosition(anchor.series))
                        }
                    }
            }.take(3)
            val enriched = coroutineScope { eligible.map { candidate -> async {
                candidate to (attempt { withTimeoutOrNull(5_000) { recordingDetail(candidate) } }.getOrNull()
                    ?.takeIf { it.sourceId == candidate.sourceId && it.id == candidate.id } ?: candidate)
            } }.map { it.await() }.toMap() }
            discovered.map { enriched[it] ?: it }
        } else discovered
        val books = available.filter { book -> matchesDiscoveryTarget(book, target) ||
            target.kind == "series" && references.any { verifiedAbbReference(book, it) }
        }
        val failed = batch.first.isFailure || batch.second.isFailure || catalog?.failures?.isNotEmpty() == true
        val warning = if (failed) "Some catalogs could not be checked. Showing available results." else null
        if (previous != null && (failed || (books.isEmpty() && previous.books.isNotEmpty()))) {
            val retained = previous.copy(
                books = (books + previous.books).distinctBy { it.sourceId to it.id },
                warning = if (failed) "Some catalogs could not be checked. Saved results are included."
                    else "No new results this time. Showing saved suggestions.",
            )
            // Keep discoveries from partial refreshes across process death, without claiming a successful check.
            if (books.isNotEmpty() || !failed) save(cacheKey, retained)
            return@withContext retained
        }
        val result = DiscoveryResult(books, now(), warning)
        if (!failed || books.isNotEmpty()) {
            save(cacheKey, result)
            dao.pruneDiscoveryCache(now() - 30L * 24 * 60 * 60 * 1000)
        }
        result
    }

    private suspend fun save(key: String, result: DiscoveryResult) {
        dao.cacheDiscovery(DiscoveryCache(key, json.encodeToString(result.copy(
            books = result.books.map { it.copy(audioUrl = null) })), result.checkedAt))
    }

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try { Result.success(block()) }
    catch (e: CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}
