package app.mybooks.data

import app.mybooks.sources.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** Immutable UI snapshot. Exhaustion is the end of this bounded catalog frontier, not all books. */
data class PickBooksFeedState(
    val books: List<CatalogBook> = emptyList(),
    val reasons: Map<String, String> = emptyMap(),
    val loading: Boolean = false,
    val exhausted: Boolean = false,
    val warning: String? = null,
    val canRetry: Boolean = false,
)

@Serializable
data class PickFeedRequest(val kind: String, val key: String, val seed: CatalogBook? = null, val query: String? = null, val offset: Int = 0, val seeds: List<CatalogBook> = emptyList(), val reason: String? = null, val recommendationScore: Double? = null)
data class PickFeedBatch(val books: List<CatalogBook>, val warning: String? = null, val retryable: Boolean = false, val next: List<PickFeedRequest> = emptyList(), val supportByWork: Map<String, Set<String>> = emptyMap())
fun interface PickFeedProvider { suspend fun load(request: PickFeedRequest, scopeKey: String, force: Boolean): PickFeedBatch }

/** Bounded graph expansion. Network work cannot replace newer preferences or the viewed prefix. */
class PickBooksFeed(private val provider: PickFeedProvider, private val pageSize: Int = 18, private val onPreferencesChanged: (List<CatalogBook>) -> Unit = {}, private val randomStart: kotlin.random.Random? = null, private val privateSession: Boolean = false) {
    private data class Candidate(val key: String, val book: CatalogBook, val origins: Set<String>, val reason: String, val order: Int, val litRpgScore: Double = 0.0, val litRpgKey: String? = null, val regular: Boolean = true)
    private val lock = Any()
    private val viewportLock = Any()
    private val mutableState = MutableStateFlow(PickBooksFeedState())
    val state: StateFlow<PickBooksFeedState> = mutableState
    private val pool = linkedMapOf<String, Candidate>()
    private val frontier = ArrayDeque<PickFeedRequest>()
    private val attempted = linkedSetOf<String>()
    private val failed = linkedMapOf<String, PickFeedRequest>()
    private var likes = emptyMap<String, CatalogBook>()
    private var enabled = emptySet<String>()
    private var scope = ""
    private var generation = 0L
    private var running: Long? = null
    private var nextRun = 0L
    @Volatile private var viewed = 0
    private var publishedKeys = emptyList<String>()
    private var visibleSize = 0
    private var order = 0
    private var excluded = emptySet<String>()
    private var litRpgKeys = emptySet<String>()

    fun configure(liked: List<CatalogBook>, local: List<CatalogBook>, enabledSources: Set<String>, scopeKey: String, excludedWorkKeys: Set<String> = emptySet(), litRpg: LitRpgPickContext? = null) = synchronized(lock) {
        if (scope != scopeKey || enabled != enabledSources) {
            generation++; scope = scopeKey; enabled = enabledSources
            // A disabled provider may not keep contributing unviewed recommendations or requests.
            val retained = mutableState.value.books.take(viewed).filterNot { it.sourceId == "librarything" || mutableState.value.reasons[catalogWorkKey(it)]?.startsWith("LibraryThing") == true }
            viewed = retained.size
            val prefix = retained.map { book ->
                if (book.sourceId == STARTER_SOURCE && "org.openlibrary.metadata" !in enabledSources) book.copy(coverUrl = null) else book
            }
            pool.clear(); frontier.clear(); attempted.clear(); failed.clear()
            prefix.forEach { add(it, emptySet(), "Previously viewed") }
            running = null
            publishedKeys = prefix.map(::catalogWorkKey)
            mutableState.value = mutableState.value.copy(books = prefix, loading = false, warning = null, canRetry = false)
            visibleSize = prefix.size
        }
        excluded = excludedWorkKeys
        likes = liked.associateBy(::catalogWorkKey)
        if (!privateSession) onPreferencesChanged(liked)
        local.takeUnless { privateSession }.orEmpty().forEach { add(it, emptySet(), "From your library and cached catalogs") }
        starterBooks("org.openlibrary.metadata" in enabled).let { books -> randomStart?.let { books.shuffled(it) } ?: books }.forEach { add(it, emptySet(), "A starting point · find audio in your sources") }
        frontier.removeAll { it.kind == "librarything" }
        if (!privateSession && "librarything" in enabled && liked.distinctBy(::catalogWorkKey).size >= 2) {
            val seedSet = liked.distinctBy(::catalogWorkKey).takeLast(12)
            val identity = seedSet.map(::catalogWorkKey).sorted().joinToString("|")
            val request = PickFeedRequest("librarything", "librarything:$identity", seeds = seedSet)
            if (request.key !in attempted) frontier.addFirst(request)
        }
        // Each like contributes independently, including likes added while another request is in flight.
        if (!privateSession && "goodreads" in enabled) liked.takeLast(MAX_LIKED_SEEDS).forEach {
            val request = PickFeedRequest("related", "related:${catalogWorkKey(it)}", seed = it)
            if (request.key !in attempted) {
                frontier.removeAll { it.key == request.key }
                frontier.addFirst(request)
            }
        }
        val litRequests = litRpg?.takeUnless { privateSession }?.let { litRpgFeedRequests(it, liked, local) }.orEmpty()
        litRpgKeys = litRequests.map { it.key }.toSet()
        frontier.removeAll { it.kind == "litrpg" }
        failed.entries.removeAll { it.value.kind == "litrpg" && it.key !in litRpgKeys }
        attempted.removeAll { it.startsWith("litrpg:") && it !in litRpgKeys }
        val seen = mutableState.value.books.take(viewed).map(::catalogWorkKey).toSet()
        pool.entries.removeAll { (key, candidate) -> candidate.litRpgKey != null && candidate.litRpgKey !in litRpgKeys && !candidate.regular && key !in seen }
        pool.replaceAll { _, candidate -> if (candidate.litRpgKey != null && candidate.litRpgKey !in litRpgKeys)
            candidate.copy(litRpgScore = 0.0, litRpgKey = null) else candidate }
        litRequests.asReversed().forEach { if (it.key !in attempted) frontier.addFirst(it) }
        frontier.firstOrNull { it.kind == "librarything" }?.let { frontier.remove(it); frontier.addFirst(it) }
        enqueue(PickFeedRequest("topics", "topics:0", query = "0"))
        (randomStart?.let { STARTER_QUERIES.shuffled(it) } ?: STARTER_QUERIES).forEach { enqueue(PickFeedRequest("search", "search:$it", query = it)) }
        liked.takeUnless { privateSession }.orEmpty().flatMap { it.tags }.distinctBy(SearchRanking::normalize).take(6).forEach { enqueue(PickFeedRequest("search", "tag:${SearchRanking.normalize(it)}", query = it)) }
        if (visibleSize == 0) visibleSize = pageSize
        publish()
    }

    /** Count includes every card the listener has reached; that complete prefix never reranks. */
    fun markViewed(count: Int) = synchronized(viewportLock) { viewed = maxOf(viewed, count.coerceIn(0, mutableState.value.books.size)) }

    suspend fun nextPage(retry: Boolean = false) = withContext(Dispatchers.Default) { nextPageInternal(retry) }

    private suspend fun nextPageInternal(retry: Boolean) {
        val run: Long
        val epoch: Long
        val requestScope: String
        val requests: List<PickFeedRequest>
        synchronized(lock) {
            if (running != null) return
            if (retry) { failed.values.forEach { attempted.remove(it.key); frontier.addFirst(it) }; failed.clear() }
            if (enabled.isEmpty()) { visibleSize += pageSize; publish(); return }
            run = ++nextRun; running = run; epoch = generation; requestScope = scope
            val viewedKeys = mutableState.value.books.take(viewed).map(::catalogWorkKey).toSet()
            val unseenCount = pool.keys.count { it !in viewedKeys && it !in likes && it !in excluded }
            requests = buildList {
                while (size < REQUESTS_PER_PAGE && frontier.isNotEmpty() && (unseenCount < pageSize * 2 ||
                        (frontier.firstOrNull()?.kind in setOf("librarything", "litrpg") || frontier.firstOrNull()?.seed?.let { catalogWorkKey(it) in likes } == true))) {
                    val request = frontier.removeFirst()
                    if (!retry && request.key in attempted) continue
                    attempted += request.key; add(request)
                }
            }
            mutableState.value = mutableState.value.copy(loading = requests.isNotEmpty(), warning = null)
        }
        val batches = mutableListOf<Pair<PickFeedRequest, PickFeedBatch>>()
        try {
            for (reserved in requests) {
                val request = synchronized(lock) {
                    val priority = frontier.firstOrNull()?.takeIf { queued -> queued.kind == "librarything" || queued.seed?.let { catalogWorkKey(it) in likes } == true }
                    if (generation == epoch && priority != null && reserved.seed?.let { catalogWorkKey(it) in likes } != true) {
                        frontier.removeFirst(); attempted.remove(reserved.key); frontier.addFirst(reserved)
                        attempted += priority.key
                        priority
                    } else reserved
                }
                val batch = try { provider.load(request, requestScope, retry) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { PickFeedBatch(emptyList(), "Some recommendations could not be checked. Saved books are still available.", true) }
                batches += request to batch
            }
            synchronized(lock) {
                if (generation != epoch || running != run) return
                batches.forEach { (request, batch) ->
                    if (request.kind == "litrpg" && request.key !in litRpgKeys) return@forEach
                    if (batch.retryable) failed[request.key] = request
                    batch.next.forEach(::enqueue)
                    val origin = request.seed?.let(::catalogWorkKey)
                    val origins = if (request.kind == "litrpg") emptySet() else origin?.let { pool[it]?.origins.orEmpty() + it } ?: emptySet()
                    (randomStart?.let { batch.books.shuffled(it) } ?: batch.books).filter { it.sourceId in enabled || it.sourceId == STARTER_SOURCE }.take(MAX_BATCH).forEach { book ->
                        add(book, batch.supportByWork[catalogWorkKey(book)] ?: origins, when (request.kind) { "litrpg" -> request.reason.orEmpty(); "librarything" -> "LibraryThing recommendations"; "related" -> "Readers also enjoyed · Goodreads"; "topics" -> "From enabled source topics"; else -> "From an enabled source catalog" },
                            litRpgScore = request.recommendationScore ?: 0.0, litRpgKey = request.key.takeIf { request.kind == "litrpg" })
                    }
                    // Continue beyond the first liked books through real recommendation nodes.
                    if (!privateSession && "goodreads" in enabled && (request.kind == "related" || request.kind == "search" || request.kind == "topics")) {
                        batch.books.distinctBy(::catalogWorkKey).take(2).forEach { book ->
                            if (frontier.count { it.kind == "related" } < MAX_RELATED) {
                                enqueue(PickFeedRequest("related", "related:${catalogWorkKey(book)}", seed = book))
                            }
                        }
                    }
                }
                visibleSize = maxOf(visibleSize + pageSize, viewed)
                running = null
                publish(batches.mapNotNull { it.second.warning }.distinct().take(2).joinToString(" ").ifBlank { null })
            }
        } catch (e: CancellationException) {
            synchronized(lock) {
                if (running == run) {
                    requests.forEach { failed[it.key] = it }
                    running = null
                    publish("Recommendation loading stopped. Retry when ready.")
                }
            }
            throw e
        }
    }

    private fun enqueue(request: PickFeedRequest) {
        if (request.key !in attempted && frontier.none { it.key == request.key } && frontier.size < MAX_FRONTIER) frontier.addLast(request)
    }
    private fun add(book: CatalogBook, origins: Set<String>, reason: String, litRpgScore: Double = 0.0, litRpgKey: String? = null) {
        val key = catalogWorkKey(book)
        val old = pool[key]
        if (old == null && pool.size >= MAX_POOL) {
            val consumed = mutableState.value.books.take(viewed).map(::catalogWorkKey).toSet() - likes.keys
            consumed.forEach { pool.remove(it) }
            if (pool.size >= MAX_POOL) return
        }
        // Prefer a real provider offer to its bare starter metadata while retaining all seed support.
        val preferred = if (old?.book?.sourceId == STARTER_SOURCE && book.sourceId != STARTER_SOURCE) book else old?.book ?: book
        pool[key] = Candidate(key, preferred, old?.origins.orEmpty() + origins, if (old == null || preferred == book || reason.startsWith("LibraryThing")) reason else old.reason, old?.order ?: order++,
            if (litRpgKey != null) litRpgScore else old?.litRpgScore ?: 0.0, litRpgKey ?: old?.litRpgKey, litRpgKey == null || old?.regular == true)
    }
    private fun publish(warning: String? = mutableState.value.warning) {
        val fixed = publishedKeys.take(viewed).toSet()
        // Count matching seeds once even when several of their tags/authors overlap a candidate.
        // Bit sets avoid scanning every liked book for every candidate on each publication.
        val seedTags = mutableMapOf<String, java.util.BitSet>()
        val seedAuthors = mutableMapOf<String, java.util.BitSet>()
        likes.values.forEachIndexed { index, book ->
            book.tags.map(SearchRanking::normalize).toSet().forEach { seedTags.getOrPut(it) { java.util.BitSet() }.set(index) }
            LocalRecommender.authorsOf(book.author).forEach { seedAuthors.getOrPut(it) { java.util.BitSet() }.set(index) }
        }
        fun matchingSeeds(keys: Collection<String>, index: Map<String, java.util.BitSet>): Int {
            val matches = java.util.BitSet()
            keys.forEach { key -> index[key]?.let(matches::or) }
            return matches.cardinality()
        }
        val authorCache = mutableMapOf<String, Set<String>>()
        val tagCache = mutableMapOf<String, String>()
        fun score(candidate: Candidate): Double {
            val support = candidate.origins.count { it in likes }
            val tags = candidate.book.tags.map { tag -> tagCache.getOrPut(tag) { SearchRanking.normalize(tag) } }.toSet()
            val tagSeeds = matchingSeeds(tags, seedTags)
            val authors = authorCache.getOrPut(candidate.book.author) { LocalRecommender.authorsOf(candidate.book.author) }
            val authorSeeds = matchingSeeds(authors, seedAuthors)
            return support * 20 + tagSeeds * 5 + authorSeeds * 2 + candidate.litRpgScore
        }
        val ranked = pool.filterKeys { it !in fixed && it !in likes && it !in excluded }.values
            .map { it to score(it) }.sortedWith(compareByDescending<Pair<Candidate, Double>> { it.second }.thenBy { it.first.order }).map { it.first }
        // Interleave author lanes rather than allowing a large single-author result batch to dominate.
        val lanes = linkedMapOf<String, ArrayDeque<Candidate>>()
        ranked.forEach { lanes.getOrPut(SearchRanking.normalize(it.book.author)) { ArrayDeque() }.addLast(it) }
        val varied = buildList {
            while (lanes.values.any { it.isNotEmpty() }) lanes.values.forEach { if (it.isNotEmpty()) add(it.removeFirst()) }
        }
        val freshReasons = varied.associate { item ->
            val support = item.origins.count { it in likes }
            item.key to if (support > 1) (if (item.reason.startsWith("LibraryThing")) "LibraryThing" else "Readers also enjoyed") + " · matches $support books you liked" else item.reason
        }
        synchronized(viewportLock) {
            // This short publication section uses cached identities, never normalization or scoring.
            val current = mutableState.value
            val currentPrefix = current.books.take(viewed)
            val prefixKeys = publishedKeys.take(currentPrefix.size)
            val currentFixed = prefixKeys.toHashSet()
            val unseen = varied.filter { it.key !in currentFixed }
            val next = unseen.take((visibleSize - currentPrefix.size).coerceAtLeast(0))
            val books = currentPrefix + next.map { it.book }
            publishedKeys = prefixKeys + next.map { it.key }
            val remaining = unseen.size > next.size
            val reasons = prefixKeys.associateWith { current.reasons[it].orEmpty() } + next.associate { it.key to freshReasons[it.key].orEmpty() }
            mutableState.value = PickBooksFeedState(books, reasons, loading = running != null,
                exhausted = !remaining && (frontier.isEmpty() || enabled.isEmpty()), warning = warning, canRetry = failed.isNotEmpty())
        }
    }

    companion object {
        const val STARTER_SOURCE = "reading-starters"
        private const val MAX_POOL = 600
        private const val MAX_FRONTIER = 48
        private const val MAX_RELATED = 24
        private const val MAX_LIKED_SEEDS = 12
        private const val MAX_BATCH = 60
        private const val REQUESTS_PER_PAGE = 3
        private val STARTER_QUERIES = listOf("science fiction", "mystery", "fantasy", "literary fiction", "history", "science")
        /** Identifiable real works only; these are metadata starting points, never invented audio offers. */
        fun starterBooks(withCovers: Boolean = false) = listOf(
            Triple("pride-and-prejudice", "Pride and Prejudice", "Jane Austen"), Triple("frankenstein", "Frankenstein", "Mary Shelley"),
            Triple("dune", "Dune", "Frank Herbert"), Triple("a-wizard-of-earthsea", "A Wizard of Earthsea", "Ursula K. Le Guin"),
            Triple("murder-on-the-orient-express", "Murder on the Orient Express", "Agatha Christie"), Triple("the-hobbit", "The Hobbit", "J. R. R. Tolkien"),
            Triple("the-left-hand-of-darkness", "The Left Hand of Darkness", "Ursula K. Le Guin"), Triple("the-time-machine", "The Time Machine", "H. G. Wells"),
        ).mapIndexed { index, (id, title, author) -> CatalogBook(STARTER_SOURCE, id, title, author,
            coverUrl = if (withCovers) "https://covers.openlibrary.org/b/isbn/${STARTER_ISBNS[index]}-M.jpg?default=false" else null) }
        private val STARTER_ISBNS = listOf("9780141439518", "9780141439471", "9780441172719", "9780547773742", "9780062693662", "9780547928227", "9780441478125", "9780141439976")
    }
}
