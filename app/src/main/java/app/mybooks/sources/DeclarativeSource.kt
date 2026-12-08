package app.mybooks.sources

import app.mybooks.sources.plugins.AcquisitionSpec
import app.mybooks.sources.plugins.DetailSpec
import app.mybooks.sources.plugins.RecordMapping
import app.mybooks.sources.plugins.PublicLibrarySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Validated installable source package (protocolVersion 1, execution "declarative-json").
 * Data only: URL templates plus path mappings. No code, scripts, auth or headers. Full guide:
 * `docs/development/declarative-plugins.md`.
 *
 * ```json
 * {
 *   "id": "org.example.books", "name": "Example", "description": "…", "version": "1.0.0",
 *   "protocolVersion": 1, "execution": "declarative-json",
 *   "capabilities": ["catalog.search", "catalog.details", "acquisition.resolve"],
 *   "domains": ["api.example.org", "img.example.org"],
 *   "baseUrl": "https://api.example.org/",
 *   "authentication": {"type": "none"},
 *   "search": {
 *     "url": "https://api.example.org/search?q={query}",
 *     "resultsPath": "results",
 *     "audioKind": "auto",
 *     "fields": {"id": "id", "title": "title", "author": "authors[].name", "cover": "image",
 *                "description": "summary", "series": "series", "audioUrl": "stream", "tags": "tags[]",
 *                "durationMs": "ms", "sizeBytes": "bytes", "releaseDate": "date", "narrator": "reader"},
 *     "vars": {"coverId": "cover_id"},
 *     "templates": {"cover": "https://img.example.org/c/{coverId}-L.jpg"}
 *   },
 *   "details": {"url": "https://api.example.org/books/{id}", "fields": {"description": "summary"}},
 *   "acquisition": {"type": "files", "filesPath": "files", "fileFields": {"name": "name"},
 *                   "fileUrl": "https://api.example.org/dl/{id}/{name:path}"}
 * }
 * ```
 * `fields` values are a path or an array of fallback paths. Only `id` and `title` are required in
 * `search.fields`. Capabilities: `catalog.search` (required), `catalog.details` (iff a `details`
 * block), `acquisition.resolve` (iff an `acquisition` block). Existing search-only packages are valid.
 */
class SourcePackage private constructor(
    val id: String,
    val name: String,
    val description: String,
    val version: String,
    val domains: List<String>,
    val searchTemplate: String,
    val resultsPath: JsonPath,
    val audioKind: String,
    val capabilities: List<String>,
    internal val mapping: RecordMapping,
    internal val details: DetailSpec?,
    internal val acquisition: AcquisitionSpec?,
    internal val publicLibrary: PublicLibrarySpec?,
    /** `search.notFoundIsEmpty`: a 404 with a JSON body means "no matches" (for APIs that answer that way). */
    val notFoundIsEmpty: Boolean = false,
) {
    val info get() = SourceInfo(id, name, description, builtIn = false)
    val permissions get() = SourcePermissions(domains, capabilities)

    companion object {
        const val PROTOCOL_VERSION = 1
        const val EXECUTION = "declarative-json"
        const val CAP_SEARCH = "catalog.search"
        const val CAP_DETAILS = "catalog.details"
        const val CAP_RESOLVE = "acquisition.resolve"
        const val CAP_PUBLIC_LIBRARY = "library.public"
        const val MAX_PACKAGE_BYTES = 64 * 1024
        const val MAX_DOMAINS = 8
        val FIELD_NAMES get() = RecordMapping.FIELD_NAMES
        private val KNOWN_CAPS = listOf(CAP_SEARCH, CAP_DETAILS, CAP_RESOLVE, CAP_PUBLIC_LIBRARY)
        private val idRegex = Regex("^[a-z0-9][a-z0-9._-]{2,63}$")
        private val versionRegex = Regex("^[0-9A-Za-z][0-9A-Za-z.+-]{0,31}$")

        /** Throws [SourceException.InvalidPackage] with the first problem found. Everything is validated here, never lazily. */
        fun parse(json: String): SourcePackage {
            if (json.toByteArray(Charsets.UTF_8).size > MAX_PACKAGE_BYTES) bad("package is larger than ${MAX_PACKAGE_BYTES / 1024} KB")
            val parsed = try {
                app.mybooks.sources.SourceJson.parse(json)
            } catch (e: Exception) {
                bad("not valid JSON")
            }
            val root = parsed as? JsonObject ?: bad("top level must be an object")

            val id = root.req("id")
            if (!idRegex.matches(id)) bad("id must match ${idRegex.pattern}")
            if (id == AudiobookDbSource.ID || id == "audiobookbay" || id in setOf("audible", "audible.owned", "libby", "downpour", "kobo", "audiobookshelf", "soulseek")) throw SourceException.ProtectedSource(id)
            val name = TextSanitizer.line(root.req("name"), 60).ifEmpty { bad("name is empty") }
            val description = TextSanitizer.line(root.str("description"), 300)
            val version = root.req("version")
            if (!versionRegex.matches(version)) bad("version is malformed")

            val protocol = (root["protocolVersion"] as? JsonPrimitive)?.intOrNull
            if (protocol != PROTOCOL_VERSION) bad("protocolVersion must be $PROTOCOL_VERSION (this app does not support $protocol)")
            if (root.str("execution") != EXECUTION) bad("execution must be \"$EXECUTION\"; scripts and code are not supported")
            val caps = (root["capabilities"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }
                ?: bad("capabilities must be an array")
            if (CAP_SEARCH !in caps) bad("capabilities must include $CAP_SEARCH")
            caps.firstOrNull { it !in KNOWN_CAPS }?.let { bad("unsupported capability '$it'") }
            if (caps.toSet().size != caps.size) bad("capabilities contains duplicates")
            val authType = ((root["authentication"] as? JsonObject)?.str("type")) ?: "none"
            if (authType != "none") bad("authentication type '$authType' is not supported")

            val domains = (root["domains"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }
                ?: bad("domains must be an array")
            if (domains.isEmpty() || domains.size > MAX_DOMAINS) bad("domains must list 1..$MAX_DOMAINS hosts")
            if (domains.toSet().size != domains.size) bad("domains contains duplicates")
            domains.forEach { d -> UrlPolicy.domainProblem(d)?.let { bad(it) } }
            val hosts = domains.toSet()

            val baseHost = UrlPolicy.requireAllowedHttps(root.req("baseUrl"), hosts, "baseUrl").host
            val search = root["search"] as? JsonObject ?: bad("search must be an object")
            val template = search.req("url")
            val searchHost = UrlPolicy.validateSearchTemplate(template, hosts).host
            if (searchHost != baseHost) bad("search.url host '$searchHost' must equal baseUrl host '$baseHost'")

            val audioKind = search.str("audioKind") ?: "auto"
            if (audioKind != "auto" && audioKind !in AudioKinds.all) bad("search.audioKind must be auto, ${AudioKinds.all.joinToString()}")

            val resultsPath = JsonPath.parse(search.str("resultsPath").orEmpty(), "search.resultsPath")
            val notFoundIsEmpty = when (val n = search["notFoundIsEmpty"]) {
                null -> false
                is JsonPrimitive -> n.takeIf { !it.isString }?.content?.toBooleanStrictOrNull() ?: bad("search.notFoundIsEmpty must be true or false")
                else -> bad("search.notFoundIsEmpty must be true or false")
            }
            val mapping = RecordMapping.parse(search, "search", hosts, requireIdAndTitle = true)

            val detailsBlock = root["details"]
            val details = if (detailsBlock == null) null else DetailSpec.parse(detailsBlock as? JsonObject ?: bad("details must be an object"), hosts)
            val acquisitionBlock = root["acquisition"]
            val acquisition = if (acquisitionBlock == null) null else
                AcquisitionSpec.parse(acquisitionBlock as? JsonObject ?: bad("acquisition must be an object"), hosts, details?.url)
            val publicLibraryBlock = root["publicLibrary"]
            val publicLibrary = if (publicLibraryBlock == null) null else
                PublicLibrarySpec.parse(publicLibraryBlock as? JsonObject ?: bad("publicLibrary must be an object"), hosts, baseHost)
            if ((details != null) != (CAP_DETAILS in caps)) {
                bad(if (details != null) "details block requires capability $CAP_DETAILS" else "capability $CAP_DETAILS requires a details block")
            }
            if ((acquisition != null) != (CAP_RESOLVE in caps)) {
                bad(if (acquisition != null) "acquisition block requires capability $CAP_RESOLVE" else "capability $CAP_RESOLVE requires an acquisition block")
            }
            if ((publicLibrary != null) != (CAP_PUBLIC_LIBRARY in caps)) {
                bad(if (publicLibrary != null) "publicLibrary block requires capability $CAP_PUBLIC_LIBRARY" else "capability $CAP_PUBLIC_LIBRARY requires a publicLibrary block")
            }
            return SourcePackage(id, name, description, version, domains, template, resultsPath, audioKind, caps, mapping, details, acquisition, publicLibrary, notFoundIsEmpty)
        }

        private fun JsonObject.req(key: String): String =
            str(key)?.trim()?.takeIf { it.isNotEmpty() } ?: bad("'$key' is required and must be a string")

        private fun bad(reason: String): Nothing = throw SourceException.InvalidPackage(reason)
    }
}

class DeclarativeSource(private val pkg: SourcePackage, private val fetcher: HttpFetcher) : CatalogSource, PublicShelfSource {
    override val info = pkg.info
    override val permissions = pkg.permissions
    private val hosts = pkg.domains.toSet()

    /** True if [resolve] can produce a plan (the package has an `acquisition` block). */
    val acquisitionLabel: String? get() = pkg.acquisition?.takeIf { it.files == null }?.external?.label

    val supportsResolution: Boolean get() = pkg.acquisition != null

    /** True if [details] fetches more metadata (the package has a `details` block). */
    val supportsDetails: Boolean get() = pkg.details != null

    override val supportsPublicLibrary: Boolean get() = pkg.publicLibrary != null
    override val publicShelves: List<String> get() = pkg.publicLibrary?.shelves.orEmpty()

    override suspend fun publicShelf(profileId: String, shelf: String, onPage: suspend (List<PublicShelfBook>) -> Unit): PublicShelfResult {
        val spec = pkg.publicLibrary ?: throw SourceException.Unsupported(pkg.id, SourcePackage.CAP_PUBLIC_LIBRARY)
        if (profileId.length !in 1..20 || profileId.any { !it.isDigit() || it !in '0'..'9' })
            throw SourceException.InvalidQuery("Public profile ID must contain only digits")
        if (shelf !in spec.shelves) throw SourceException.InvalidQuery("This public shelf is not offered by the source")
        val seen = LinkedHashMap<String, PublicShelfBook>()
        val pageSignatures = HashSet<List<String>>()
        for (page in 1..PublicLibrarySpec.MAX_PAGES) {
            currentCoroutineContext().ensureActive()
            val url = spec.url.expand(hosts) { key -> when (key) {
                "profileId" -> profileId
                "shelf" -> shelf
                "page" -> page.toString()
                else -> null
            } } ?: throw SourceException.InvalidQuery("Public shelf URL could not be formed")
            val entries = try {
                spec.books(fetcher.get(url, hosts).requireOk(), pkg.id, shelf, hosts)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SourceException) {
                return PublicShelfResult(seen.values.toList(), false, e.message)
            }
            currentCoroutineContext().ensureActive()
            if (entries.isEmpty()) return PublicShelfResult(seen.values.toList(), true)
            val ids = entries.map { it.book.id }
            if (!pageSignatures.add(ids)) return PublicShelfResult(seen.values.toList(), false, "The public shelf repeated a page")
            val fresh = entries.filter { it.book.id !in seen }
            if (fresh.isEmpty()) return PublicShelfResult(seen.values.toList(), false, "The public shelf returned no new books")
            fresh.forEach { seen[it.book.id] = it }
            onPage(fresh)
        }
        return PublicShelfResult(seen.values.toList(), false, "The public shelf reached the 50-page limit")
    }

    override suspend fun search(query: String): List<CatalogBook> {
        val q = normalizeQuery(query)
        return searchWithVariants(q) { variant ->
            val r = fetcher.get(UrlPolicy.expandSearch(pkg.searchTemplate, variant), hosts)
            val body = r.body.trimStart()
            if (pkg.notFoundIsEmpty && r.status == 404 && (body.startsWith("{") || body.startsWith("["))) emptyList() else map(r.requireOk())
        }
    }

    /** Pure: apply the package mapping to a response body. Bad individual items are skipped. */
    fun map(body: String): List<CatalogBook> {
        val root = parseJson(body)
        val selected = pkg.resultsPath.select(root)
        if (selected.isEmpty()) throw SourceException.SourceChanged("results not found at '${pkg.resultsPath.source}'")
        val items = selected.flatMap { if (it is JsonArray) it else listOf(it) }
        return items.asSequence().mapNotNull { (it as? JsonObject)?.let(::mapItem) }.take(MAX_RESULTS).toList()
    }

    private fun mapItem(o: JsonObject): CatalogBook? {
        val id = pkg.mapping.idOf(o) ?: return null
        val book = pkg.mapping.book(o, id, pkg.id, hosts, pkg.audioKind)
        return if (book.title.isEmpty()) null else book
    }

    /**
     * Richer metadata for [book] from the `details` request. Source and book id are always kept.
     * On any [SourceException] (offline, 404, changed response) or when the package has no details
     * block, returns [book] unchanged: search metadata is always a valid fallback. Cancellation propagates.
     */
    suspend fun details(book: CatalogBook): CatalogBook {
        val spec = pkg.details ?: return book
        requireOwn(book)
        return try {
            val url = spec.url.expand(hosts) { if (it == "id") book.id else null }
                ?: throw SourceException.SourceChanged("book id cannot be used in the details URL")
            mergeDetails(book, fetcher.get(url, hosts).requireOk())
        } catch (_: SourceException) {
            book
        }
    }

    /** Pure: merge a details response body onto [book] (non-empty detail values win). */
    fun mergeDetails(book: CatalogBook, body: String): CatalogBook {
        val spec = pkg.details ?: return book
        val o = parseJson(body) as? JsonObject ?: throw SourceException.SourceChanged("details response is not an object")
        return mergeDetails(book, spec.mapping.book(o, book.id, pkg.id, hosts, pkg.audioKind))
    }

    private fun mergeDetails(book: CatalogBook, d: CatalogBook): CatalogBook = book.copy(
        title = d.title.ifEmpty { book.title },
        author = d.author.ifEmpty { book.author },
        description = d.description.ifEmpty { book.description },
        coverUrl = d.coverUrl ?: book.coverUrl,
        series = d.series ?: book.series,
        audioUrl = d.audioUrl ?: book.audioUrl,
        audioKind = if (d.audioUrl != null) d.audioKind else book.audioKind,
        tags = d.tags.ifEmpty { book.tags },
        durationMs = if (d.durationMs > 0) d.durationMs else book.durationMs,
        sizeBytes = if (d.sizeBytes > 0) d.sizeBytes else book.sizeBytes,
        releaseDate = d.releaseDate ?: book.releaseDate,
        sourceUrl = d.sourceUrl ?: book.sourceUrl,
        language = d.language ?: book.language,
        uploadDate = d.uploadDate ?: book.uploadDate,
        seeders = d.seeders ?: book.seeders,
        narrator = d.narrator ?: book.narrator,
        priceLabel = d.priceLabel ?: book.priceLabel,
        availabilityLabel = d.availabilityLabel ?: book.availabilityLabel,
        // sourceId and id intentionally untouched.
    )

    /**
     * Resolves [book] into a plan: [AcquisitionPlan.Ready] with every validated HTTP audio file,
     * [AcquisitionPlan.ExternalAction] for the source's product page, or [AcquisitionPlan.Unavailable]
     * (retryable for transient failures). Never throws [SourceException]; cancellation propagates.
     */
    suspend fun resolve(book: CatalogBook): AcquisitionPlan {
        val spec = pkg.acquisition ?: return AcquisitionPlan.Unavailable("This source does not resolve audio", retryable = false)
        if (book.sourceId != pkg.id) return AcquisitionPlan.Unavailable("This book belongs to another source", retryable = false)
        val files = spec.files ?: return external(spec, book) ?: AcquisitionPlan.Unavailable("This source has no page for this book", retryable = false)
        val fileSpecUrl = files.url ?: pkg.details!!.url
        val url = fileSpecUrl.expand(hosts) { if (it == "id") book.id else null }
            ?: return external(spec, book) ?: AcquisitionPlan.Unavailable("This book id cannot be used with the source", retryable = false)
        val root = try {
            parseJson(fetcher.get(url, hosts).requireOk())
        } catch (e: SourceException) {
            return when (e) {
                is SourceException.Network, is SourceException.RateLimited -> AcquisitionPlan.Unavailable(e.message.orEmpty(), retryable = true)
                is SourceException.BadStatus -> {
                    if (e.httpStatus >= 500) AcquisitionPlan.Unavailable(e.message.orEmpty(), retryable = true)
                    else external(spec, book) ?: AcquisitionPlan.Unavailable(e.message.orEmpty(), retryable = false)
                }
                else -> external(spec, book) ?: AcquisitionPlan.Unavailable(e.message.orEmpty(), retryable = false)
            }
        }
        val items = files.items(root, pkg.id, book.id, hosts)
            ?: return AcquisitionPlan.Unavailable("This book has too many audio files to download automatically", retryable = false)
        if (items.isEmpty()) {
            return external(spec, book) ?: AcquisitionPlan.Unavailable("The source lists no downloadable audio files for this book", retryable = false)
        }
        return AcquisitionPlan.Ready(items, locator = "${pkg.id}:${book.id}")
    }

    private fun external(spec: AcquisitionSpec, book: CatalogBook): AcquisitionPlan.ExternalAction? {
        val ext = spec.external ?: return null
        val url = ext.url.expand(hosts) { if (it == "id") book.id else null } ?: return null
        return AcquisitionPlan.ExternalAction(url, ext.label)
    }

    private fun requireOwn(book: CatalogBook) {
        if (book.sourceId != pkg.id) throw SourceException.SourceNotFound(book.sourceId)
    }

    private fun parseJson(body: String): JsonElement = try {
        app.mybooks.sources.SourceJson.parse(body)
    } catch (e: Exception) {
        throw SourceException.SourceChanged("response is not JSON", e)
    }
}
