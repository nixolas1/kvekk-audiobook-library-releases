package app.mybooks.sources.libby

import app.mybooks.sources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Public library identity, independent of a library card or account. */
data class LibbyLibrary(val key: String, val name: String, val location: String = "") {
    init {
        require(KEY.matches(key)) { "Invalid library key" }
        require(name.isNotBlank() && name.length <= 200) { "Invalid library name" }
        require(location.length <= 200) { "Invalid library location" }
    }
    companion object {
        internal val KEY = Regex("[a-zA-Z0-9][a-zA-Z0-9_-]{0,99}")
        val DEICHMAN = LibbyLibrary("deichman", "Deichman", "Oslo, Norway")
    }
}

class LibbyLibraryDirectory(private val fetcher: HttpFetcher) {
    suspend fun search(query: String): List<LibbyLibrary> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        require(q.length <= 100 && q.none { it.isISOControl() }) { "Enter a shorter library name or city" }
        val encoded = URLEncoder.encode(q, "UTF-8").replace("+", "%20")
        val matches = parse(fetcher.get("https://locate.libbyapp.com/autocomplete/$encoded", setOf("locate.libbyapp.com")).requireOk())
        return matches
    }

    suspend fun resolveLibrary(library: LibbyLibrary): LibbyLibrary {
        val metadata = app.mybooks.sources.SourceJson.parse(fetcher.get("https://thunder.api.overdrive.com/v2/libraries/${library.key}", setOf("thunder.api.overdrive.com")).requireOk()).jsonObject
        val key = metadata["preferredKey"]?.jsonPrimitive?.contentOrNull ?: throw SourceException.SourceChanged("Missing library key")
        val name = metadata["name"]?.jsonPrimitive?.contentOrNull ?: library.name
        return library.copy(key = key, name = name)
    }

    companion object {
        internal fun parse(json: String): List<LibbyLibrary> {
            val root = app.mybooks.sources.SourceJson.parse(json).jsonObject
            if (root["branches"] !is JsonArray && root["systems"] !is JsonArray)
                throw SourceException.SourceChanged("Library directory response changed")
            val found = mutableListOf<LibbyLibrary>()
            fun add(system: JsonObject, location: String) {
                val key = system["fulfillmentId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val name = system["name"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                if (LibbyLibrary.KEY.matches(key) && name.isNotBlank() && name.length <= 200)
                    found += LibbyLibrary(key, name, location.take(200))
            }
            (root["systems"] as? JsonArray)?.forEach { (it as? JsonObject)?.let { s -> add(s, "") } }
            (root["branches"] as? JsonArray)?.forEach { branch ->
                val b = branch as? JsonObject ?: return@forEach
                val location = listOf("city", "country").mapNotNull { b[it]?.jsonPrimitive?.contentOrNull }.distinct().joinToString(", ")
                (b["systems"] as? JsonArray)?.forEach { (it as? JsonObject)?.let { s -> add(s, location) } }
            }
            return found.distinctBy { it.key }.take(50)
        }
    }
}

/** Adapts only the exact bundled package; custom source packages retain their own behavior. */
class LibbyCatalogSource(
    private val json: String,
    private val fetcher: HttpFetcher,
    private val selections: () -> List<LibbyLibrary>,
) : CatalogSource {

    private val original = SourcePackage.parse(json)
    private fun activeLibraries(): List<LibbyLibrary> =
        selections().distinctBy { it.key }.ifEmpty { listOf(LibbyLibrary.DEICHMAN) }
    override val permissions get() = original.permissions.copy(domains = original.domains + "libbyapp.com")
    override val info get() = activeLibraries().let { libs ->
        val label = if (libs.size == 1) "Libby · ${libs.first().name}" else "Libby · ${libs.size} libraries"
        original.info.copy(name = label, description = "Browse your libraries and borrow in Libby. Download your loans and listen in Kvekk.")
    }
    private val taxonomies = ConcurrentHashMap<String, List<BrowseTopic>>()
    override suspend fun topics(): List<BrowseTopic> {
        val libs = activeLibraries().take(3)
        val sourceId = info.id
        val collected = mutableListOf<List<BrowseTopic>>()
        var lastError: Exception? = null
        for (library in libs) {
            val cached = taxonomies[library.key]
            if (cached != null) {
                collected += cached
                continue
            }
            try {
                val body = fetcher.get(mediaUrl(library.key, "perPage=1"), original.domains.toSet()).requireOk()
                val parsed = parseTopics(body, sourceId, library.key)
                taxonomies[library.key] = parsed
                collected += parsed
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                lastError = error
            }
        }
        if (collected.isEmpty()) {
            throw lastError ?: SourceException.SourceChanged("Libby subjects changed")
        }
        return if (collected.size == 1) collected.single()
        else collected.flatten().distinctBy { it.label.lowercase(Locale.ROOT) }.distinctBy { it.id }
    }
    override suspend fun browseTopic(topic: BrowseTopic): List<CatalogBook> {
        require(topic.sourceId == info.id && ':' in topic.id) { "Library changed; choose a subject again" }
        val key = topic.id.substringBefore(':')
        val library = activeLibraries().firstOrNull { it.key == key }
            ?: throw IllegalArgumentException("Library changed; choose a subject again")
        val id = topic.id.substringAfter(':')
        require(id.matches(Regex("[0-9]+"))) { "Invalid Libby subject" }
        return mapMedia(fetcher.get(mediaUrl(library.key, "perPage=24&subject=$id"), original.domains.toSet()).requireOk(), library)
    }
    override suspend fun search(query: String): List<CatalogBook> {
        val libraries = activeLibraries()
        val normalized = normalizeQuery(query)
        val semaphore = Semaphore(4)
        val outcomes = coroutineScope {
            libraries.map { library ->
                async {
                    semaphore.withPermit {
                        try {
                            Result.success(
                                searchWithVariants(normalized) { variant ->
                                    val encoded = UrlPolicy.encodeQuery(variant)
                                    mapMedia(
                                        fetcher.get(mediaUrl(library.key, "perPage=24&query=$encoded"), original.domains.toSet()).requireOk(),
                                        library,
                                    )
                                }
                            )
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            Result.failure(error)
                        }
                    }
                }
            }.awaitAll()
        }
        val successes = outcomes.mapNotNull { it.getOrNull() }
        if (successes.isEmpty()) {
            throw outcomes.firstNotNullOf { it.exceptionOrNull() }
        }
        return successes.flatten().distinctBy { it.id }.take(50)
    }
    private fun mapMedia(body: String, library: LibbyLibrary): List<CatalogBook> {
        val items = app.mybooks.sources.SourceJson.parse(body).jsonObject["items"] as? JsonArray
            ?: throw SourceException.SourceChanged("Libby results changed")
        val mapped = DeclarativeSource(original, fetcher).map(body)
        val tags = items.mapNotNull { it as? JsonObject }.associate { item ->
            item["id"]?.jsonPrimitive?.content.orEmpty() to (item["subjects"] as? JsonArray).orEmpty().mapNotNull {
                (it as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
            }
        }
        val availability = items.mapNotNull { it as? JsonObject }.associate { item ->
            val id = item["id"]?.jsonPrimitive?.content.orEmpty()
            fun count(key: String) = (item[key] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
            id to LibbyCatalogAvailability(library.key, id, count("holdsCount"), count("estimatedWaitDays"))
        }
        return mapped.map { it.copy(libbyAvailability = availability[it.id], id = "${library.key}:${it.id}", tags = tags[it.id].orEmpty(),
            availabilityLabel = listOfNotNull(it.availabilityLabel, library.name).joinToString(" · ")) }
    }
    companion object {
        internal fun mediaUrl(key: String, params: String) = "https://thunder.api.overdrive.com/v2/libraries/$key/media?mediaTypes=audiobook&$params"
        internal fun parseTopics(body: String, sourceId: String, libraryKey: String): List<BrowseTopic> {
            val root = app.mybooks.sources.SourceJson.parse(body).jsonObject
            val items = root["facets"]?.jsonObject?.get("subjects")?.jsonObject?.get("items") as? JsonArray
                ?: throw SourceException.SourceChanged("Libby subjects changed")
            return items.mapNotNull { value ->
                val item = value as? JsonObject ?: return@mapNotNull null
                val id = item["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val label = item["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (!id.matches(Regex("[0-9]+")) || label.isEmpty()) return@mapNotNull null
                BrowseTopic(sourceId, "$libraryKey:$id", label, item["totalItems"]?.jsonPrimitive?.intOrNull, "subject")
            }.distinctBy { it.id }.take(200)
        }
    }
    fun resolve(book: CatalogBook): AcquisitionPlan.ExternalAction {
        val parts = book.id.split(':', limit = 2)
        val key = if (parts.size == 2) parts[0] else LibbyLibrary.DEICHMAN.key
        val id = parts.last()
        require(LibbyLibrary.KEY.matches(key) && id.matches(Regex("[0-9]+"))) { "Invalid Libby title reference" }
        return AcquisitionPlan.ExternalAction("https://libbyapp.com/library/$key/everything/page-1/$id", "Borrow in Libby")
    }
}
