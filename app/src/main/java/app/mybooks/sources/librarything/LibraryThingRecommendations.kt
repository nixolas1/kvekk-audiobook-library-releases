package app.mybooks.sources.librarything

import app.mybooks.sources.*
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

fun interface LibraryThingTransport { suspend fun request(key: String, isbns: List<String>): String }
interface LibraryThingBibliography {
    suspend fun isbnFor(book: CatalogBook): String?
    suspend fun bookFor(isbn: String): CatalogBook?
    suspend fun booksFor(isbns: List<String>): Map<String, CatalogBook> = isbns.mapNotNull { isbn -> bookFor(isbn)?.let { isbn to it } }.toMap()
}
@Serializable data class LibraryThingResult(
    val books: List<CatalogBook> = emptyList(), val support: Map<String, Set<String>> = emptyMap(),
    val warning: String? = null, val retryable: Boolean = false,
)
@Serializable internal data class LibraryThingCandidate(val work: String, val isbns: List<String>, val origins: Set<String>, val rank: Int)
@Serializable private data class EvidenceCache(val at: Long, val candidates: List<LibraryThingCandidate>)
@Serializable private data class RecommendationCache(val at: Long, val result: LibraryThingResult)

/** One multi-work request per normalized seed set; no titles, browsing events or local IDs go to LibraryThing. */
class LibraryThingRecommendations(
    private val connection: LibraryThingConnection,
    private val quota: LibraryThingQuota,
    private val transport: LibraryThingTransport,
    private val bibliography: LibraryThingBibliography,
    private val cacheDir: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val debounceMillis: Long = 1_500,
) {
    private val gate = Mutex()
    @Volatile private var currentSeeds: Set<String>? = null
    fun setCurrentSeeds(seeds: List<CatalogBook>) { currentSeeds = seeds.distinctBy(::catalogWorkKey).takeLast(12).map(::catalogWorkKey).toSet() }
    private fun current(seeds: List<CatalogBook>) = currentSeeds?.let { it == seeds.map(::catalogWorkKey).toSet() } ?: true
    suspend fun load(seeds: List<CatalogBook>, metadataEnabled: Boolean): LibraryThingResult {
        val session = connection.session() ?: return LibraryThingResult()
        if (!metadataEnabled) return LibraryThingResult(warning = "Enable Open Library to identify LibraryThing recommendations by ISBN.")
        delay(debounceMillis)
        return gate.withLock {
            if (!connection.isCurrent(session) || !current(seeds)) return@withLock LibraryThingResult()
            val resolved = linkedMapOf<String, String>()
            val identitiesReady = withTimeoutOrNull(12_000) {
                for (seed in seeds.distinctBy(::catalogWorkKey).takeLast(12)) {
                    if (!connection.isCurrent(session) || !current(seeds)) return@withTimeoutOrNull false
                    val isbn = (seed.isbn?.let(::canonicalIsbn) ?: bibliography.isbnFor(seed)?.let(::canonicalIsbn)) ?: continue
                    val prior = resolved[isbn]
                    if (prior != null && prior != catalogWorkKey(seed)) return@withTimeoutOrNull false
                    resolved[isbn] = catalogWorkKey(seed)
                }
                true
            }
            if (identitiesReady != true) return@withLock LibraryThingResult(warning = "ISBN identification paused before making a LibraryThing request. Try again later.", retryable = true)
            if (resolved.values.distinct().size < 2) return@withLock LibraryThingResult(warning = "LibraryThing needs ISBN matches for at least two distinct books you liked.")
            val fingerprint = session.revision.toString() + ":" + resolved.keys.sorted().joinToString(",")
            val name = MessageDigest.getInstance("SHA-256").digest(fingerprint.toByteArray()).joinToString("") { "%02x".format(it) }
            val file = File(cacheDir, "$name.json")
            val cached = runCatching { Json.decodeFromString<RecommendationCache>(file.readText()) }.getOrNull()
            val evidenceFile = File(cacheDir, "$name.evidence.json")
            val savedEvidence = runCatching { Json.decodeFromString<EvidenceCache>(evidenceFile.readText()) }.getOrNull()
                ?.takeIf { now() - it.at in 0 until 7 * 24 * 60 * 60_000L }
            val ttl = if (cached?.result?.retryable == true) 15 * 60_000L else 7 * 24 * 60 * 60_000L
            if (cached != null && now() - cached.at in 0 until ttl && (!cached.result.retryable || savedEvidence == null) && connection.isCurrent(session)) return@withLock cached.result
            if (!connection.isCurrent(session) || !current(seeds)) return@withLock LibraryThingResult()
            val result = try {
                val evidence = savedEvidence?.candidates ?: run {
                    val allowance = quota.reserve()
                    if (!allowance.allowed) return@withLock (cached?.result ?: LibraryThingResult()).copy(warning = "LibraryThing's local request allowance is paused. Saved recommendations remain available.", retryable = true)
                    val response = transport.request(session.key, resolved.keys.sorted())
                    if (!connection.isCurrent(session) || !current(seeds)) return@withLock LibraryThingResult()
                    val parsed = parseEvidence(response, resolved)
                    // Preserve only validated work IDs/ISBNs/support/rank before optional metadata IO.
                    cacheDir.mkdirs()
                    val pendingEvidence = File(cacheDir, "$name.evidence.pending")
                    pendingEvidence.writeText(Json.encodeToString(EvidenceCache(now(), parsed)))
                    if (!connection.isCurrent(session) || !current(seeds)) { pendingEvidence.delete(); return@withLock LibraryThingResult() }
                    check(pendingEvidence.renameTo(evidenceFile)) { "Could not save recommendation evidence" }
                    parsed
                }
                withTimeoutOrNull(20_000) { resolveEvidence(evidence) }
                    ?: LibraryThingResult(warning = "LibraryThing recommendations are saved. ISBN identification timed out; retry without another LibraryThing request.", retryable = true)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { (cached?.result ?: LibraryThingResult()).copy(warning = "LibraryThing could not return or identify recommendations. Check your key or try later.", retryable = true) }
            if (!connection.isCurrent(session) || !current(seeds)) return@withLock LibraryThingResult()
            cacheDir.mkdirs()
            val pending = File(cacheDir, "$name.pending")
            pending.writeText(Json.encodeToString(RecommendationCache(now(), result)))
            if (connection.isCurrent(session)) {
                if (!pending.renameTo(file)) { pending.delete(); return@withLock result }
                cacheDir.listFiles()?.filter { it.extension == "json" }?.sortedByDescending { it.lastModified() }?.drop(24)?.forEach { it.delete() }
            } else pending.delete()
            result
        }
    }
    private fun parseEvidence(body: String, inputs: Map<String, String>): List<LibraryThingCandidate> {
        val root = app.mybooks.sources.SourceJson.parse(body).jsonObject
        val inputWorks = linkedMapOf<String, String>()
        root["request"]?.jsonArray.orEmpty().forEach { item ->
            val record = item.jsonObject
            val isbn = record["isbn"]?.jsonPrimitive?.contentOrNull?.let(::canonicalIsbn)
            val work = record["work"]?.jsonPrimitive?.contentOrNull
            if (isbn != null && work != null && inputs[isbn] != null) inputWorks[work] = inputs.getValue(isbn)
        }
        check(inputWorks.values.toSet().size == inputs.values.toSet().size) { "Unmapped input work" }
        return (root["recommendations"]?.jsonArray ?: error("Missing recommendations")).take(16).mapIndexedNotNull { index, item ->
            val record = item.jsonObject
            val work = record["work"]?.jsonPrimitive?.contentOrNull?.takeIf { it.matches(Regex("[0-9]+")) } ?: return@mapIndexedNotNull null
            val origins = record["fromworks"]?.jsonArray.orEmpty().mapNotNull { inputWorks[it.jsonPrimitive.content] }.toSet()
            val isbns = record["isbns"]?.jsonArray.orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull?.let(::canonicalIsbn) }.distinct().take(2)
            if (origins.isEmpty() || isbns.isEmpty()) null else LibraryThingCandidate(work, isbns, origins, index + 1)
        }
    }
    private suspend fun resolveEvidence(evidence: List<LibraryThingCandidate>): LibraryThingResult {
        val identified = bibliography.booksFor(evidence.flatMap { it.isbns }.distinct())
        val books = mutableListOf<CatalogBook>()
        val support = linkedMapOf<String, Set<String>>()
        evidence.sortedBy { it.rank }.forEach { candidate ->
            val actual = candidate.isbns.firstNotNullOfOrNull { identified[it] } ?: return@forEach
            val book = actual.copy(sourceId = "librarything", id = candidate.work, sourceUrl = "https://www.librarything.com/work/${candidate.work}", audioUrl = null, audioKind = null)
            books += book; support[catalogWorkKey(book)] = candidate.origins
        }
        return LibraryThingResult(books.distinctBy(::catalogWorkKey), support,
            warning = if (evidence.isNotEmpty() && books.isEmpty()) "LibraryThing results are saved, but their ISBNs could not be identified. Retry identification without another LibraryThing request." else null,
            retryable = evidence.isNotEmpty() && books.isEmpty())
    }
}
