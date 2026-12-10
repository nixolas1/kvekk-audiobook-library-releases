package app.mybooks.sources

import app.mybooks.sources.librarything.canonicalIsbn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only the chosen image is copied into the library. Other edition metadata stays with its source. */
internal data class CoverCandidate(
    val image: String,
    val title: String,
    val author: String,
    val provider: String,
    val page: String?,
    val exactEdition: Boolean,
    val thumbnail: Boolean = false,
)

internal data class CoverSearchResult(
    val candidates: List<CoverCandidate> = emptyList(),
    val unavailable: List<String> = emptyList(),
    val searching: Boolean = true,
)

internal data class CoverSearchProvider(val name: String, val search: suspend (CatalogBook) -> List<CoverCandidate>)

internal class CoverSearch(private val providers: List<CoverSearchProvider>) {
    suspend fun search(seed: CatalogBook, onUpdate: (CoverSearchResult) -> Unit) = coroutineScope {
        val gate = Semaphore(4)
        val replies = Channel<Pair<Int, List<CoverCandidate>?>>(Channel.UNLIMITED)
        val batches = arrayOfNulls<List<CoverCandidate>>(providers.size)
        val unavailable = mutableListOf<String>()
        onUpdate(CoverSearchResult(searching = providers.isNotEmpty()))
        providers.forEachIndexed { index, provider ->
            launch {
                val found = gate.withPermit {
                    try {
                        withTimeoutOrNull(15_000) { provider.search(seed) }
                    } catch (_: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        null
                    } catch (_: Exception) {
                        null
                    }
                }
                replies.send(index to found)
            }
        }
        repeat(providers.size) { completed ->
            val (index, found) = replies.receive()
            if (found == null) unavailable += providers[index].name else batches[index] = found
            val ranked = batches.filterNotNull().flatten()
                .sortedWith(compareByDescending<CoverCandidate> { it.exactEdition }.thenBy { it.thumbnail })
                .distinctBy { it.image }.take(60)
            onUpdate(CoverSearchResult(ranked, unavailable.toList(), completed + 1 < providers.size))
        }
    }
}

private const val OPEN_LIBRARY = "org.openlibrary.metadata"
private val libraryCoverPath = Regex("""/b/(id|isbn|olid)/([a-zA-Z0-9]+)-[SML]\.jpg""")
private val libraryWorkPath = Regex("""/?works/OL\d+W""")

private fun coverImage(book: CatalogBook): String? {
    val image = book.coverUrl ?: return null
    if (image.startsWith("abs-cover://") && book.sourceId == "audiobookshelf") return image
    val url = image.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    if (url.host != "covers.openlibrary.org") return url.toString()
    val match = libraryCoverPath.matchEntire(url.encodedPath) ?: return url.toString()
    return url.newBuilder().encodedPath("/b/${match.groupValues[1]}/${match.groupValues[2]}-L.jpg")
        .setQueryParameter("default", "false").build().toString()
}

internal fun coverCandidate(seed: CatalogBook, book: CatalogBook, provider: String, thumbnail: Boolean = false): CoverCandidate? {
    val exactEdition = seed.isbn?.let(::canonicalIsbn)?.let { it == book.isbn?.let(::canonicalIsbn) } == true
    val matches = if (coverSearchAuthor(seed) == null)
        SearchRanking.normalize(seed.title) == SearchRanking.normalize(book.title)
    else sameDetailWork(seed, book)
    if (!exactEdition && !matches) return null
    val image = coverImage(book) ?: return null
    val page = book.sourceUrl?.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }?.toString()
        ?: if (book.sourceId == OPEN_LIBRARY && libraryWorkPath.matches(book.id)) "https://openlibrary.org/${book.id.trimStart('/')}" else null
    return CoverCandidate(image, book.title, book.author, provider, page, exactEdition, thumbnail)
}

internal fun coverSearchAuthor(seed: CatalogBook) =
    seed.author.takeUnless { SearchRanking.normalize(it) in setOf("", "unknown", "unknown author") }

internal fun SourceRegistry.coverSearch(): CoverSearch {
    val archive = InternetArchiveCovers(OkHttpFetcher())
    val online = CoverSearchProvider("Internet Archive", archive::search)
    val enabled = sources.value.filter { discoveryEnabled(it.id) && it.id !in DOWNLOAD_ONLY_SOURCES }
    val catalogs = enabled.map { source ->
        CoverSearchProvider(source.name) { seed ->
            val title = detailSearchTitle(seed)
            val query = listOfNotNull(title, coverSearchAuthor(seed)).joinToString(" ")
            suspend fun matches(term: String) = search(term, source.id).mapNotNull { coverCandidate(seed, it, source.name) }
            val found = matches(query)
            if (found.isEmpty() && query != title) matches(title) else found
        }
    }
    return CoverSearch(listOf(online) + catalogs)
}
