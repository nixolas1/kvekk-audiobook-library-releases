package app.mybooks.companion

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class CompanionRepository(
    private val client: LibGenClient,
    private val downloader: CompanionDownloader,
    private val store: CompanionStore,
    private val candidateLimit: Int = 8,
) {
    private val mutableStates = MutableStateFlow<Map<String, CompanionState>>(emptyMap())
    val states: StateFlow<Map<String, CompanionState>> = mutableStates.asStateFlow()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val generations = ConcurrentHashMap<String, Long>()
    private val active = ConcurrentHashMap<String, Job>()
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    fun state(bookId: String): CompanionState = states.value[bookId] ?: CompanionState.Idle
    private fun publish(bookId: String, state: CompanionState) { mutableStates.update { it + (bookId to state) } }

    /** Runs [open] (or [fetch] for a [candidate]) outside the caller's lifecycle, so a download survives closing the viewer. [clear] cancels it. */
    fun request(bookId: String, bookTitle: String, bookAuthor: String, audioChapterTitles: List<String>, candidate: CompanionCandidate? = null) {
        val generation = generations[bookId] ?: 0L
        background.launch {
            if ((generations[bookId] ?: 0L) != generation) return@launch
            try {
                if (candidate == null) open(bookId, bookTitle, bookAuthor, audioChapterTitles, generation)
                else fetch(bookId, bookTitle, bookAuthor, audioChapterTitles, candidate, generation)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
    }

    suspend fun open(bookId: String, bookTitle: String, bookAuthor: String, audioChapterTitles: List<String>, submittedGeneration: Long = generations[bookId] ?: 0L): CompanionModel =
        locks.getOrPut(bookId) { Mutex() }.withLock {
            if ((generations[bookId] ?: 0L) != submittedGeneration) throw CancellationException("Companion was cleared")
            withContext(Dispatchers.IO) {
                val job = currentCoroutineContext().job
                synchronized(generations) {
                    if ((generations[bookId] ?: 0L) != submittedGeneration) throw CancellationException("Companion was cleared")
                    active[bookId] = job
                }
                val generation = submittedGeneration
                try {
                    val cached = store.model(bookId)
                    if (cached != null && store.epubFile(bookId) != null) {
                        val refreshed = cached.copy(chapters = ChapterMatcher.match(audioChapterTitles, cached.epub))
                        synchronized(generations) {
                            if ((generations[bookId] ?: 0L) != submittedGeneration) throw CancellationException("Companion was cleared")
                            if (refreshed != cached) store.save(refreshed)
                            publish(bookId, CompanionState.Ready(refreshed))
                        }
                        return@withContext refreshed
                    }
                    publish(bookId, CompanionState.Searching)
                    var readablePasses = 0
                    suspend fun search(query: String): List<LibGenResult> = try {
                        client.search(query) { rows ->
                            CompanionRanking.rank(bookTitle, bookAuthor, emptyList(), rows).any { it.language.equals("English", true) }
                        }.also { readablePasses++ }
                    } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
                    val queries = companionSearchQueries(bookTitle, bookAuthor)
                    val illustrated = search("${queries.first()} illustrated")
                    val plain = search(queries.first()).toMutableList()
                    for (query in queries.drop(1)) {
                        if (CompanionRanking.rank(bookTitle, bookAuthor, illustrated, plain).isNotEmpty()) break
                        plain += search(query)
                    }
                    if (readablePasses == 0) throw CompanionUnreachable()

                    val ranked = CompanionRanking.rank(bookTitle, bookAuthor, illustrated, plain).take(candidateLimit.coerceAtLeast(0))
                    val rejected = (illustrated + plain).filter {
                        !it.extension.equals("epub", true) && CompanionRanking.authorCompatible(bookAuthor, it.author) &&
                            companionWorkCompatible(bookTitle, bookAuthor, it)
                    }.map { CompanionRanking.candidate(bookTitle, it, false) }.distinctBy { it.md5 }
                        .sortedByDescending { it.score }.take(candidateLimit.coerceAtLeast(0))
                    store.saveCandidates(bookId, ranked + rejected)
                    if (ranked.isEmpty()) {
                        publish(bookId, CompanionState.NotFound(rejected))
                        throw CompanionNotFound()
                    }
                    var failure: Exception? = null
                    val unreadable = store.rejectedEditions(bookId)
                    val available = ranked.filterNot { it.md5 in unreadable }
                    if (available.isEmpty()) throw CompanionDownloadException("No readable companion edition")
                    for (candidate in available.take(3)) {
                        try {
                            return@withContext fetchInternal(bookId, audioChapterTitles, candidate,
                                ranked.filterNot { it.md5 == candidate.md5 } + rejected, generation)
                        } catch (e: CancellationException) { throw e } catch (e: Exception) {
                            failure = e
                            publish(bookId, CompanionState.Error(e.message ?: "Cannot read companion EPUB", true))
                        }
                    }
                    throw failure ?: CompanionNotFound()
                } catch (e: CancellationException) { throw e } catch (e: CompanionNotFound) { throw e }
                catch (e: CompanionUnreachable) { publish(bookId, CompanionState.Unreachable); throw e }
                catch (e: Exception) { publish(bookId, CompanionState.Error(e.message ?: "Cannot open companion book", true)); throw e }
                finally { active.remove(bookId, job) }
            }
        }

    @Suppress("UNUSED_PARAMETER")
    suspend fun fetch(bookId: String, bookTitle: String, bookAuthor: String, audioChapterTitles: List<String>, candidate: CompanionCandidate, submittedGeneration: Long = generations[bookId] ?: 0L): CompanionModel =
        locks.getOrPut(bookId) { Mutex() }.withLock {
            if ((generations[bookId] ?: 0L) != submittedGeneration) throw CancellationException("Companion was cleared")
            withContext(Dispatchers.IO) {
                val job = currentCoroutineContext().job
                synchronized(generations) {
                    if ((generations[bookId] ?: 0L) != submittedGeneration) throw CancellationException("Companion was cleared")
                    active[bookId] = job
                }
                try {
                    fetchInternal(bookId, audioChapterTitles, candidate, store.candidates(bookId).filterNot { it.md5 == candidate.md5 }, submittedGeneration)
                } catch (e: CancellationException) { throw e }
                catch (e: CompanionUnreachable) { publish(bookId, CompanionState.Unreachable); throw e }
                catch (e: Exception) { publish(bookId, CompanionState.Error(e.message ?: "Cannot open companion book", true)); throw e }
                finally { active.remove(bookId, job) }
            }
        }

    private suspend fun fetchInternal(bookId: String, audio: List<String>, candidate: CompanionCandidate, alternatives: List<CompanionCandidate>, generation: Long): CompanionModel {
        val url = client.downloadUrl(candidate.md5)
        val referer = url.newBuilder().encodedPath("/ads.php").query(null).addQueryParameter("md5", candidate.md5).build()
        val directory = store.directory(bookId)
        val pending = File(directory, "pending.epub")
        try {
            publish(bookId, CompanionState.Downloading(candidate, 0, null))
            downloader.download(url, referer, pending) { bytes, total ->
                if ((generations[bookId] ?: 0L) == generation) publish(bookId, CompanionState.Downloading(candidate, bytes, total))
            }
            publish(bookId, CompanionState.Analyzing)
            // LibGen records each file's MD5; it also rejects a file glued onto a stale partial download.
            if (!pending.companionMd5().equals(candidate.md5, ignoreCase = true)) {
                pending.delete()
                throw CompanionDownloadException("Downloaded file does not match this edition's checksum")
            }
            val context = currentCoroutineContext()
            val staged = try {
                val epub = EpubAnalyzer.analyze(pending) { context.ensureActive() }
                context.ensureActive()
                val model = CompanionModel(bookId, candidate, epub, ChapterMatcher.match(audio, epub), alternatives)
                context.ensureActive()
                store.prepare(pending, model)
            } catch (e: IllegalArgumentException) {
                context.ensureActive()
                synchronized(generations) {
                    if ((generations[bookId] ?: 0L) == generation) store.rejectEdition(bookId, candidate.md5)
                }
                throw e
            }
            return synchronized(generations) {
                if ((generations[bookId] ?: 0L) != generation) throw CancellationException("Companion was cleared")
                store.activate(staged)
                val published = staged
                publish(bookId, CompanionState.Ready(published))
                published
            }
        } finally { pending.delete() }
    }

    fun clear(bookId: String) {
        synchronized(generations) {
            generations.compute(bookId) { _, current -> (current ?: 0L) + 1 }
            active.remove(bookId)?.cancel(CancellationException("Companion was cleared"))
            store.clear(bookId)
            publish(bookId, CompanionState.Idle)
        }
    }
}
