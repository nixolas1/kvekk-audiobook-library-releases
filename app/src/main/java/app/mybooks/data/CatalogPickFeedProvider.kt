package app.mybooks.data

import app.mybooks.AudiobookApp
import app.mybooks.sources.*
import app.mybooks.sources.librarything.*
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

fun createPickBooksFeed(app: AudiobookApp): PickBooksFeed {
    val recommendations = LibraryThingRecommendations(
        app.libraryThing,
        LibraryThingQuota(File(app.noBackupFilesDir, "librarything-quota.json")),
        LibraryThingHttpTransport(),
        OpenLibraryIsbnResolver(File(app.filesDir, "librarything-isbn-cache")),
        File(app.noBackupFilesDir, "librarything-recommendations"),
    )
    return PickBooksFeed(CatalogPickFeedProvider(app.sources, File(app.filesDir, "pick-books-catalog-cache"), recommendations,
        LitRpgPickFeedProvider(loadIndex = { app.seriesPicks.load(false) }, search = { query -> app.sources.searchAll(query) })),
        onPreferencesChanged = { liked -> recommendations.setCurrentSeeds(
            if (app.sources.discoveryEnabled("org.openlibrary.metadata") && app.libraryThing.state.value.enabled) liked else emptyList()) })
}

/** Uses only installed/enabled catalog adapters; Goodreads retains its existing reader-recommendation cache. */
class CatalogPickFeedProvider(private val sources: SourceRegistry, private val directory: File, private val libraryThing: LibraryThingRecommendations? = null, private val litRpg: LitRpgPickFeedProvider? = null, private val persistCache: Boolean = true) : PickFeedProvider {
    @Serializable private data class Cached(val books: List<CatalogBook>, val checkedAt: Long, val next: List<PickFeedRequest> = emptyList())
    private val json = Json { ignoreUnknownKeys = true }
    private val taxonomy = java.util.concurrent.ConcurrentHashMap<String, List<BrowseTopic>>()
    override suspend fun load(request: PickFeedRequest, scopeKey: String, force: Boolean): PickFeedBatch = withContext(Dispatchers.IO) {
        val enabled = sources.sources.value.filter { sources.discoveryEnabled(it.id) }.map { it.id }.toSet()
        if (request.kind == "librarything") {
            val result = libraryThing?.load(request.seeds, "org.openlibrary.metadata" in enabled) ?: return@withContext PickFeedBatch(emptyList())
            return@withContext PickFeedBatch(result.books, result.warning, result.retryable, supportByWork = result.support)
        }
        if (enabled.isEmpty()) return@withContext PickFeedBatch(emptyList())
        if (request.kind == "related" && "goodreads" !in enabled) return@withContext PickFeedBatch(emptyList())
        val baseKey = request.key.substringBefore(":offset:")
        val cacheKey = scopeKey + ":" + baseKey
        val digest = MessageDigest.getInstance("SHA-256").digest(cacheKey.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(directory, "$digest.json")
        val cached = if (persistCache) runCatching { json.decodeFromString<Cached>(file.readText()) }.getOrNull() else null
        val now = System.currentTimeMillis()
        if (!force && cached != null && now - cached.checkedAt in 0 until 12 * 60 * 60_000L) {
            return@withContext page(request, cached.books.filter { it.sourceId in enabled }, next = cached.next)
        }
        try {
            val result = withTimeoutOrNull(25_000) {
                when (request.kind) {
                    "litrpg" -> litRpg?.load(request) ?: PickFeedBatch(emptyList())
                    "related" -> {
                        val value = sources.relatedGoodreads(requireNotNull(request.seed), force)
                        PickFeedBatch(value.books, value.warning, value.stale || value.warning != null)
                    }
                    "search" -> {
                        val value = sources.searchAll(request.query.orEmpty())
                        PickFeedBatch(value.books, if (value.failures.isNotEmpty()) "Some enabled catalogs could not be checked." else null, value.failures.isNotEmpty())
                    }
                    "topics" -> {
                        val topics = taxonomy[scopeKey] ?: sources.browseTopics().let { batch ->
                            if (batch.topics.isEmpty() && batch.failures.isNotEmpty()) error("Topics unavailable")
                            batch.topics.filter { it.sourceId in enabled }.also { taxonomy[scopeKey] = it }
                        }
                        // Interleave providers before selecting each bounded topic page.
                        val lanes = topics.groupBy { it.sourceId }.values.map { ArrayDeque(it) }
                        val varied = buildList { while (lanes.any { it.isNotEmpty() }) lanes.forEach { if (it.isNotEmpty()) add(it.removeFirst()) } }
                        val refs = varied.drop((request.query?.toIntOrNull() ?: 0) * 3).take(3)
                        if (refs.isEmpty()) PickFeedBatch(emptyList()) else sources.browseTopicRefs(refs).let { value ->
                            PickFeedBatch(value.books, if (value.failures.isNotEmpty()) "Some enabled topics could not be checked." else null, value.failures.isNotEmpty(),
                                next = if (varied.size > (request.query?.toIntOrNull() ?: 0) * 3 + 3) listOf(PickFeedRequest("topics", "topics:${(request.query?.toIntOrNull() ?: 0) + 1}", query = ((request.query?.toIntOrNull() ?: 0) + 1).toString())) else emptyList())
                        }
                    }
                    else -> PickFeedBatch(emptyList())
                }
            } ?: error("Catalog request timed out")
            val valid = result.books.filter { it.sourceId in enabled }.distinctBy(::catalogWorkKey).take(600)
            // A partial provider failure must not overwrite useful offline evidence.
            val books = (valid + if (result.retryable) cached?.books.orEmpty() else emptyList()).distinctBy(::catalogWorkKey).take(600)
            if (persistCache && !result.retryable) {
                directory.mkdirs()
                val pending = File(directory, "$digest.pending")
                pending.writeText(json.encodeToString(Cached(books.map { it.copy(audioUrl = null) }, now, result.next)))
                if (!pending.renameTo(file)) { file.writeText(pending.readText()); pending.delete() }
                directory.listFiles()?.filter { it.extension == "json" }?.sortedByDescending { it.lastModified() }?.drop(72)?.forEach { it.delete() }
            }
            page(request, books, result.warning, result.retryable, result.next)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            page(request, cached?.books.orEmpty().filter { it.sourceId in enabled },
                if (cached != null) "Showing saved recommendations. Catalogs could not be refreshed." else "Recommendations could not be loaded. Retry to check your enabled sources.", true, cached?.next.orEmpty())
        }
    }
    private fun page(request: PickFeedRequest, books: List<CatalogBook>, warning: String? = null, retryable: Boolean = false, next: List<PickFeedRequest> = emptyList()): PickFeedBatch {
        val remaining = books.drop(request.offset).take(60)
        val continuation = if (books.size > request.offset + 60) listOf(request.copy(
            key = request.key.substringBefore(":offset:") + ":offset:${request.offset + 60}", offset = request.offset + 60)) else next
        return PickFeedBatch(remaining, warning, retryable, continuation)
    }
}
