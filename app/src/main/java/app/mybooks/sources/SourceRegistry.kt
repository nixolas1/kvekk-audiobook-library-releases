package app.mybooks.sources

import android.content.Context
import app.mybooks.sources.libby.*
import app.mybooks.sources.audible.AudibleMarkets
import app.mybooks.sources.audible.AudibleParsers
import app.mybooks.sources.audible.AudibleSource
import app.mybooks.sources.auth.AndroidSecretStore
import app.mybooks.sources.plugins.html.HtmlCatalogSource
import app.mybooks.sources.plugins.html.HtmlSourcePackage
import app.mybooks.sources.marketplace.Marketplace
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.File
import java.security.MessageDigest

data class SourceAccount(val sourceId: String, val signedIn: Boolean)

/** Account-independent plugins use the same discovery/acquisition boundary as the native Audible client. */
class SourceRegistry(
    context: Context,
    private val nativeSources: NativeSourceRegistry = NativeSourceRegistry(emptyList()),
    private val readAsset: (String) -> String = { path -> context.assets.open(path).bufferedReader().use { it.readText() } },
) {
    private val context = context.applicationContext
    private val selection = DiscoverySelection(this.context)
    val discoverySelection = selection.state
    fun discoveryEnabled(id: String) = sourceEnabled(discoverySelection.value, id)
    fun selectDiscoverySources(ids: Set<String>) = selection.update(
        if (app.mybooks.DistributionChannel.isPlayDistribution) {
            selectionAfterVisibleEdit(discoverySelection.value, ids, sources.value.map { it.id }.toSet())
        } else ids
    )
    /** True when turning [id] on for discovery must first show its one-time usage terms. */
    fun needsSourceTerms(id: String) = !selection.termsAccepted(id)
    fun acceptSourceTerms(id: String) = selection.acceptTerms(id)
    fun discoveryScope() = sources.value.filter { discoveryEnabled(it.id) }.map { it.id }.sorted().joinToString(",")
    private fun discoveryProviders(sourceId: String?) = store.allSources().filter {
        discoveryEnabled(it.info.id) &&
            if (sourceId == null) it.info.id !in DOWNLOAD_ONLY_SOURCES else it.info.id == sourceId
    }
    private val secrets = AndroidSecretStore(this.context)
    private val dir = File(this.context.filesDir, "sources")
    private val fetcher = OkHttpFetcher()
    private val libbyPrefs = this.context.getSharedPreferences("libby-library", 0)
    private fun readLibbyLibraries(): List<LibbyLibrary> {
        val raw = libbyPrefs.getString("libraries", null)
        if (!raw.isNullOrBlank()) {
            val parsed = runCatching {
                app.mybooks.sources.SourceJson.parse(raw).jsonArray.mapNotNull { element ->
                    val obj = element as? JsonObject ?: return@mapNotNull null
                    val key = obj["key"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val location = obj["location"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    runCatching { LibbyLibrary(key, name, location) }.getOrNull()
                }.distinctBy { it.key }
            }.getOrNull()
            if (!parsed.isNullOrEmpty()) return parsed
        }
        val legacy = runCatching {
            LibbyLibrary(
                libbyPrefs.getString("key", null) ?: LibbyLibrary.DEICHMAN.key,
                libbyPrefs.getString("name", null) ?: LibbyLibrary.DEICHMAN.name,
                libbyPrefs.getString("location", null).orEmpty(),
            )
        }.getOrDefault(LibbyLibrary.DEICHMAN)
        return listOf(legacy)
    }
    private val _libbyLibraries = MutableStateFlow(readLibbyLibraries())
    val libbyLibraries: StateFlow<List<LibbyLibrary>> get() = _libbyLibraries
    private val _libbyLibrary = MutableStateFlow(_libbyLibraries.value.first())
    val libbyLibrary: StateFlow<LibbyLibrary> get() = _libbyLibrary
    private fun persistLibbyLibraries(libraries: List<LibbyLibrary>) {
        val normalized = libraries.distinctBy { it.key }.ifEmpty { listOf(LibbyLibrary.DEICHMAN) }
        val primary = normalized.first()
        val array = buildJsonArray {
            normalized.forEach { lib ->
                addJsonObject {
                    put("key", lib.key)
                    put("name", lib.name)
                    put("location", lib.location)
                }
            }
        }
        libbyPrefs.edit()
            .putString("libraries", array.toString())
            .putString("key", primary.key)
            .putString("name", primary.name)
            .putString("location", primary.location)
            .apply()
        _libbyLibraries.value = normalized
        _libbyLibrary.value = primary
    }

    /** Libraries removed through Manage libraries; connected-card sync must not resurrect them. */
    private fun removedLibbyKeys(): Set<String> =
        libbyPrefs.getStringSet("removedLibraries", emptySet()).orEmpty()

    private fun setLibbyLibraryRemoved(key: String, removed: Boolean) {
        val updated = removedLibbyKeys().toMutableSet()
        if (removed) updated += key else updated -= key
        libbyPrefs.edit().putStringSet("removedLibraries", updated).apply()
    }
    private val libbyDirectory = LibbyLibraryDirectory(fetcher)
    suspend fun searchLibbyLibraries(query: String) = libbyDirectory.search(query)
    fun supportsLibbyLibrarySelection() = runCatching { store.source(LIBBY_SOURCE_ID) is LibbyCatalogSource }.getOrDefault(false)
    suspend fun selectLibbyLibrary(candidate: LibbyLibrary) = withContext(Dispatchers.IO) {
        require(supportsLibbyLibrarySelection()) { "Install the included Libby source first" }
        val library = libbyDirectory.resolveLibrary(candidate)
        setLibbyLibraryRemoved(library.key, false)
        setLibbyLibraryRemoved(candidate.key, false)
        val updated = listOf(library) + _libbyLibraries.value.filterNot { it.key == library.key || it.key == candidate.key }
        persistLibbyLibraries(updated)
        store.refreshInfo()
    }
    suspend fun addLibbyLibrary(candidate: LibbyLibrary) = withContext(Dispatchers.IO) {
        require(supportsLibbyLibrarySelection()) { "Install the included Libby source first" }
        val library = libbyDirectory.resolveLibrary(candidate)
        setLibbyLibraryRemoved(library.key, false)
        setLibbyLibraryRemoved(candidate.key, false)
        val current = _libbyLibraries.value
        val updated = if (current.any { it.key == library.key }) {
            current.map { if (it.key == library.key) library else it }
        } else {
            current.filterNot { it.key == candidate.key } + library
        }
        persistLibbyLibraries(updated)
        store.refreshInfo()
    }
    fun removeLibbyLibrary(key: String) {
        val current = _libbyLibraries.value
        if (current.size <= 1) return
        val updated = current.filterNot { it.key == key }
        if (updated.size == current.size || updated.isEmpty()) return
        persistLibbyLibraries(updated)
        setLibbyLibraryRemoved(key, true)
        store.refreshInfo()
    }
    fun syncConnectedLibbyLibraries(cards: List<LibbyCard>) {
        val connected = linkedMapOf<String, LibbyLibrary>()
        for (card in cards) {
            val key = card.libraryKey?.takeIf { LibbyLibrary.KEY.matches(it) } ?: continue
            val name = card.libraryName?.trim()?.takeIf { it.isNotBlank() }?.take(200) ?: key
            val existing = connected[key]
            if (existing == null) {
                connected[key] = LibbyLibrary(key, name)
            } else if (existing.name.equals(key, ignoreCase = true) && !name.equals(key, ignoreCase = true)) {
                connected[key] = existing.copy(name = name)
            }
        }
        if (connected.isEmpty()) return
        val current = _libbyLibraries.value
        val untouchedDefault = current == listOf(LibbyLibrary.DEICHMAN) &&
            !libbyPrefs.contains("libraries") &&
            !libbyPrefs.contains("key")
        val updated = if (untouchedDefault && LibbyLibrary.DEICHMAN.key !in connected) {
            connected.values.toList()
        } else {
            val upgraded = current.map { existing ->
                val incoming = connected[existing.key]
                if (incoming != null && existing.name.equals(existing.key, ignoreCase = true) && !incoming.name.equals(existing.key, ignoreCase = true)) {
                    existing.copy(name = incoming.name)
                } else {
                    existing
                }
            }
            val presentKeys = upgraded.map { it.key }.toSet()
            val removed = removedLibbyKeys()
            upgraded + connected.values.filterNot { it.key in presentKeys || it.key in removed }
        }
        if (updated != current) {
            persistLibbyLibraries(updated)
            store.refreshInfo()
        }
    }
    fun libbyLibraryName(key: String?): String? {
        val clean = key?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return _libbyLibraries.value.firstOrNull { it.key == clean }?.name
    }
    val audible = AudibleSource(secrets)
    private val goodreadsRelated = app.mybooks.sources.goodreads.GoodreadsRelated(File(this.context.cacheDir, "goodreads-related"), { search(it, "goodreads") })
    suspend fun relatedGoodreads(book: CatalogBook, force: Boolean = false): app.mybooks.sources.goodreads.GoodreadsRelatedResult {
        check(sources.value.any { it.id == "goodreads" }) { "Install the Goodreads source to see its recommendations." }
        return goodreadsRelated.load(book, force)
    }
    private fun createPackage(json: String): CatalogSource {
        require(json.toByteArray().size <= SourcePackage.MAX_PACKAGE_BYTES) { "Source package is too large." }
        return when (app.mybooks.sources.SourceJson.parse(json).jsonObject["execution"]?.jsonPrimitive?.content) {
            SourcePackage.EXECUTION -> {
                val pkg = SourcePackage.parse(json)
                val bundled = if (pkg.id == LIBBY_SOURCE_ID) runCatching { readAsset("plugins/deichman-libby.source.json") }.getOrNull() else null
                if (bundled != null && app.mybooks.sources.SourceJson.parse(json) == app.mybooks.sources.SourceJson.parse(bundled))
                    LibbyCatalogSource(json, fetcher) { _libbyLibraries.value }
                else DeclarativeSource(pkg, fetcher)
            }
            HtmlSourcePackage.EXECUTION -> {
                val pkg = HtmlSourcePackage.parse(json)
                if (pkg.id == "audiobookbay") {
                    val catalog = Marketplace.parse(readAsset("marketplace.json"), OFFICIAL_CATALOG_BASE)
                    val entry = catalog.entries.singleOrNull { it.id == pkg.id } ?: throw SourceException.ProtectedSource(pkg.id)
                    val bundled = readAsset(bundledPackageAssetPath(entry.packageUrl))
                    requireBundledAbbPackage(json, bundled, entry)
                }
                HtmlCatalogSource(pkg, secrets)
            }
            else -> throw SourceException.InvalidPackage("Unsupported plugin runtime. This app supports declarative JSON and HTML sources.")
        }
    }
    private val includedSourceKinds: Map<String, String> by lazy {
        runCatching { Marketplace.parse(readAsset("marketplace.json"),
            OFFICIAL_CATALOG_BASE)
            .entries.associate { it.id to it.kind } }.getOrDefault(emptyMap())
    }
    /** Same semantic kinds displayed by the included marketplace; unknown community sources stay unclassified. */
    fun sourceKindLabels(): Map<String, String> = includedSourceKinds + mapOf(
        "audible" to "Owned audiobooks", "audiobookdb" to "Metadata only", "soulseek" to "Peer-to-peer downloads")
    private val bundledPackages: List<String>? = if (app.mybooks.DistributionChannel.isPlayDistribution) {
        val catalog = Marketplace.parse(readAsset("marketplace.json"), OFFICIAL_CATALOG_BASE)
        catalog.entries.map { entry ->
            readAsset(bundledPackageAssetPath(entry.packageUrl)).also {
                Marketplace.verify(it, entry)
            }
        }
    } else null
    private val store = SourceStore(dir, fetcher, listOf(audible) + nativeSources.all.mapNotNull { it.catalog },
        bundledPackages = bundledPackages, packageFactory = ::createPackage)
    init { if (!app.mybooks.DistributionChannel.isPlayDistribution) installIncludedOnce() }
    private val _accounts = MutableStateFlow(accountSnapshot())
    val accounts: StateFlow<List<SourceAccount>> get() = _accounts
    val sources: StateFlow<List<SourceInfo>> get() = store.sources
    /** Local loaded/auth state only; this does not claim that a provider is reachable. */
    internal fun supportDiagnostics() = sources.value.map { source ->
        val account = accounts.value.firstOrNull { it.sourceId == source.id }
        app.mybooks.support.PluginDiagnostic(source.id, signedIn = account?.signedIn)
    }
    val loadProblems: List<String> get() = store.loadProblems
    fun isSourceAvailable(id: String): Boolean =
        sources.value.any { it.id == id } || nativeSources[id] != null ||
            (id == AudibleSource.LIBRARY_SOURCE_ID && sources.value.any { it.id == AudibleSource.CATALOG_SOURCE_ID })

    /** Seed trusted bundled packages once; deleting one is permanent until the user reinstalls it. */
    private fun installIncludedOnce() {
        val prefs = context.getSharedPreferences("source-plugin-bootstrap", 0)
        installBundledMarketplace(
            readAsset = readAsset,
            dir = dir,
            store = store,
            prefs = prefs,
            selection = selection,
        )
    }

    private fun accountSnapshot() = listOf(SourceAccount("audible", runCatching { audible.isAuthenticated() }.getOrDefault(false))) +
        store.allSources().filterIsInstance<HtmlCatalogSource>().filter { "account.sign-in" in it.permissions.capabilities }
            .map { SourceAccount(it.info.id, runCatching { it.isAuthenticated() }.getOrDefault(false)) }

    private fun refreshAccounts() { _accounts.value = accountSnapshot() }
    suspend fun signIn(sourceId: String, username: String, password: String) = withContext(Dispatchers.IO) {
        try {
            val source = store.source(sourceId) as? HtmlCatalogSource ?: throw SourceException.Unsupported(sourceId, "password sign-in")
            source.login(username, password)
        } finally { refreshAccounts() }
    }
    suspend fun signInAudiobookBay(username: String, password: String) = signIn("audiobookbay", username, password)
    suspend fun completeAudibleLogin(callbackUrl: String) = withContext(Dispatchers.IO) {
        try { audible.completeLogin(callbackUrl) } finally { refreshAccounts() }
    }
    suspend fun signOut(sourceId: String) = withContext(Dispatchers.IO) {
        try {
            if (sourceId == "audible") audible.logout()
            else (store.source(sourceId) as? HtmlCatalogSource)?.logout() ?: throw SourceException.Unsupported(sourceId, "sign out")
        } finally { refreshAccounts() }
    }
    suspend fun audibleLibrary(): List<CatalogBook> = withContext(Dispatchers.IO) {
        try { audible.library().map { it.normalizedMetadata() } } finally { refreshAccounts() }
    }
    fun supportsPublicLibrary(sourceId: String): Boolean =
        (runCatching { store.source(sourceId) }.getOrNull() as? PublicShelfSource)?.supportsPublicLibrary == true

    fun publicShelves(sourceId: String): List<String> =
        (runCatching { store.source(sourceId) }.getOrNull() as? PublicShelfSource)?.publicShelves.orEmpty()

    suspend fun publicShelf(sourceId: String, profileId: String, shelf: String, onPage: suspend (List<PublicShelfBook>) -> Unit = {}): PublicShelfResult = withContext(Dispatchers.IO) {
        val source = store.source(sourceId) as? PublicShelfSource
            ?: throw SourceException.Unsupported(sourceId, "public library")
        source.publicShelf(profileId, shelf, onPage)
    }

    suspend fun detail(book: CatalogBook): CatalogBook = withContext(Dispatchers.IO) {
        val source = runCatching { store.source(book.sourceId) }.getOrNull() as? CatalogDetailSource
            ?: return@withContext book
        try { source.detail(book).normalizedMetadata() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: SourceException) { throw e }
        catch (e: Throwable) { throw SourceException.SourceChanged("Source unavailable", e) }
    }

    suspend fun search(query: String, sourceId: String): List<CatalogBook> = withContext(Dispatchers.IO) {
        try { store.search(query, sourceId) } finally { refreshAccounts() }
    }
    suspend fun searchAll(query: String, sourceId: String? = null, onUpdate: (CatalogSearchBatch) -> Unit = {}): CatalogSearchBatch = withContext(Dispatchers.IO) {
        try { searchCatalogs(query, discoveryProviders(sourceId), onUpdate = onUpdate) }
        finally { refreshAccounts() }
    }
    /** Public provider taxonomy, preserving opaque tag paths/category IDs and provider counts. */
    suspend fun browseTopics(): BrowseTopicsBatch = withContext(Dispatchers.IO) {
        kotlinx.coroutines.supervisorScope {
            val batches = discoveryProviders(null).map { provider -> async {
                try {
                    val topics = kotlinx.coroutines.withTimeoutOrNull(15_000) { provider.topics() }
                    if (topics == null) BrowseTopicsBatch(emptyList(), mapOf(provider.info.id to "Topics timed out"))
                    else BrowseTopicsBatch(topics, emptyMap())
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Throwable) { BrowseTopicsBatch(emptyList(), mapOf(provider.info.id to "Topics unavailable")) }
            } }
            val finished = batches.map { it.await() }
            BrowseTopicsBatch(finished.flatMap { it.topics }, finished.flatMap { it.failures.entries }.associate { it.toPair() })
        }
    }
    suspend fun browseTopicRefs(refs: List<BrowseTopic>, sourceId: String? = null, onUpdate: (CatalogSearchBatch) -> Unit = {}): CatalogSearchBatch = withContext(Dispatchers.IO) {
        val selected = refs.filter { discoveryEnabled(it.sourceId) && (sourceId == null || it.sourceId == sourceId) }.distinctBy { it.sourceId }
        if (selected.isEmpty()) return@withContext CatalogSearchBatch(emptyList(), mapOf((sourceId ?: "topics") to "This source does not offer this topic. Choose another topic or search."), 0)
        val providers = selected.map { ref ->
            val provider = store.source(ref.sourceId)
            object : CatalogSource {
                override val info = provider.info
                override val permissions = provider.permissions
                override suspend fun search(query: String) = provider.browseTopic(ref)
                override suspend fun browse(topic: String) = provider.browseTopic(ref)
            }
        }
        try { searchCatalogs(selected.first().label, providers, onUpdate = onUpdate, browse = true) }
        finally { refreshAccounts() }
    }
    /** Genre/topic browse across sources (or one); providers without a real taxonomy report unsupported browsing. */
    suspend fun browseAll(topic: String, sourceId: String? = null, onUpdate: (CatalogSearchBatch) -> Unit = {}): CatalogSearchBatch = withContext(Dispatchers.IO) {
        try { searchCatalogs(topic, discoveryProviders(sourceId), onUpdate = onUpdate, browse = true) }
        finally { refreshAccounts() }
    }
    suspend fun resolve(book: CatalogBook): AcquisitionPlan = withContext(Dispatchers.IO) {
        try {
            if (book.sourceId == SourceStore.RETIRED_GUILD_ID)
                return@withContext AcquisitionPlan.Unavailable("This source is no longer supported. Saved books and downloaded audio are kept.", retryable = false)
            if (book.sourceId in setOf("audible", AudibleSource.LIBRARY_SOURCE_ID)) audible.resolve(book)
            else when (val source = store.source(book.sourceId)) {
                is LibbyCatalogSource -> source.resolve(book)
                is HtmlCatalogSource -> source.resolve(book)
                is DeclarativeSource -> if (source.supportsResolution) source.resolve(book) else {
                    // Persisted catalog fields are display data. Fetch this recording again before acquisition.
                    val fresh = freshAcquisitionBook(source, book)
                    planFor(fresh)
                }
                else -> planFor(book)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: SourceException) { throw e }
        catch (e: Throwable) { throw SourceException.SourceChanged("Source unavailable", e) }
        finally { refreshAccounts() }
    }
    suspend fun resolveReference(locator: String): AcquisitionPlan {
        require(locator.length <= 300 && ':' in locator) { "Invalid source reference." }
        val id = locator.substringBefore(':'); val bookId = locator.substringAfter(':')
        val source = store.source(id) as? DeclarativeSource ?: throw SourceException.Unsupported(id, "file resolution")
        require(source.supportsResolution) { "This plugin cannot refresh downloads." }
        return source.resolve(CatalogBook(id, bookId, "", ""))
    }
    fun canRefreshDownloads(sourceId: String) = (runCatching { store.source(sourceId) }.getOrNull() as? DeclarativeSource)?.supportsResolution == true
    fun canResolve(book: CatalogBook): Boolean {
        nativeSources[book.sourceId]?.let { return it.downloads != null || it.offlineDownloads != null }
        if (book.sourceId in setOf("audible", AudibleSource.LIBRARY_SOURCE_ID)) return true
        val source = runCatching { store.source(book.sourceId) }.getOrNull() ?: return false
        return source.permissions.capabilities.any { it in setOf("acquisition.resolve", "acquisition.external") } ||
            (source is DeclarativeSource && book.audioUrl != null)
    }
    fun actionLabel(book: CatalogBook, owned: Boolean = false): String {
        if (book.sourceId == "audible" || book.sourceId == AudibleSource.LIBRARY_SOURCE_ID) {
            return audibleActionLabel(owned || book.sourceId == AudibleSource.LIBRARY_SOURCE_ID, _accounts.value.any { it.sourceId == "audible" && it.signedIn })
        }
        val source = runCatching { store.source(book.sourceId) }.getOrNull()
        if (source != null && "acquisition.external" in source.permissions.capabilities) return "Open ${source.info.name}"
        return if (source is LibbyCatalogSource) "Listen with Libby" else if (source is DeclarativeSource) source.acquisitionLabel ?: "Download audio" else "Download audio"
    }
    /** Public store page for an Audible catalog title (never an audio location); null for other sources. */
    fun externalTitleUrl(book: CatalogBook): String? =
        if (book.sourceId == AudibleSource.CATALOG_SOURCE_ID && AudibleParsers.ASIN.matches(book.id)) {
            "https://${(audible.signedInMarket() ?: AudibleMarkets.US).storeHost}/pd/${book.id}"
        } else null
    suspend fun install(json: String, origin: String = SourceStore.ORIGIN_UNKNOWN): SourceInfo = withContext(Dispatchers.IO) {
        if (app.mybooks.DistributionChannel.isPlayDistribution) return@withContext store.install(json, origin)
        // Validate first. A package changing its account boundaries must not inherit old session cookies.
        val incoming = createPackage(json)
        val oldFile = File(dir, SourceStore.fileName(incoming.info.id))
        if (oldFile.exists() && sessionBoundaryChanged(oldFile.readText(), json, store.originOf(incoming.info.id), origin)) {
            (runCatching { store.source(incoming.info.id) }.getOrNull() as? HtmlCatalogSource)?.logout()
            secrets.delete("${incoming.info.id}.session")
        }
        store.install(json, origin).also { refreshAccounts() }
    }
    /** The installed package that installing [json] would replace, if any. */
    suspend fun replacementOf(json: String): InstalledSummary? = withContext(Dispatchers.IO) { store.replacementOf(json) }
    suspend fun preview(json: String): SourcePermissions = withContext(Dispatchers.IO) {
        require(json.toByteArray().size <= SourcePackage.MAX_PACKAGE_BYTES) { "Source package is too large." }
        store.preview(json)
    }
    suspend fun remove(id: String) {
        if (app.mybooks.DistributionChannel.isPlayDistribution) throw SourceException.ProtectedSource(id)
        val source = store.source(id)
        require(!source.info.builtIn) { "Included native sources cannot be removed." }
        (source as? HtmlCatalogSource)?.logout()
        store.remove(id); refreshAccounts()
    }
    fun allowedHosts(sourceId: String): Set<String> = store.source(sourceId).permissions.domains.toSet()
    fun sourcePageUrl(sourceId: String, raw: String?): String? =
        UrlPolicy.allowedHttpsOrNull(raw, runCatching { allowedHosts(sourceId) }.getOrDefault(emptySet()))
    fun isTrustedLibby(sourceId: String): Boolean =
        runCatching { store.source(sourceId) is LibbyCatalogSource }.getOrDefault(false)
    fun planFor(book: CatalogBook): AcquisitionPlan {
        val source = store.source(book.sourceId)
        if (nativeSources[book.sourceId] != null || (source !is DeclarativeSource && source !is HtmlCatalogSource))
            return AcquisitionPlan.Unavailable("This source does not provide downloadable audio references.", false)
        if ("acquisition.external" in source.permissions.capabilities) {
            val url = UrlPolicy.allowedHttpsOrNull(book.sourceUrl, source.permissions.domains.toSet())
                ?: return AcquisitionPlan.Unavailable("This source has no verified product page for this edition.", false)
            return AcquisitionPlan.ExternalAction(url, "Open ${source.info.name}")
        }
        return AcquisitionPlanner.planFor(book, allowedHosts(book.sourceId))
    }
}

internal const val OFFICIAL_CATALOG_BASE = "https://raw.githubusercontent.com/nixolas1/kvekk-audiobook-library-releases/main/marketplace/marketplace.json"
internal val OPTIONAL_BUNDLED_SOURCES = setOf("audiobookbay")
private const val LIBBY_SOURCE_ID = "no.deichman.libby"
/** SHA-256 of the previously bundled 1.0.0 package; never match a modified or newer user package. */
private const val OLD_LIBBY_SHA256 = "1d7cc9ef3311b34e6b3900a035b34670bb0fbeb24db0a77c2bdb7aad44579d3a"
/** SHA-256 of the previously bundled LibriVox 1.1.0 package (archive.org search, no narrator). */
internal const val OLD_LIBRIVOX_SHA256 = "b77ddfbfe3f243a33d984ae1e6b5315ef29ee5b042b0c3ecda611aae50665797"
private val BUNDLED_UPGRADES = mapOf(LIBBY_SOURCE_ID to OLD_LIBBY_SHA256, "org.archive.librivox" to OLD_LIBRIVOX_SHA256)

internal fun bundledPackageAssetPath(packageUrl: String): String {
    val tail = packageUrl.substringAfter("/main/", "")
    val path = if (tail.startsWith("marketplace/")) tail.removePrefix("marketplace/") else tail
    require(path.startsWith("plugins/") && ".." !in path) { "Invalid bundled plugin asset path." }
    return path
}

internal fun installBundledMarketplace(
    readAsset: (String) -> String,
    dir: File,
    store: SourceStore,
    prefs: android.content.SharedPreferences,
    selection: DiscoverySelection,
    catalogBaseUrl: String = OFFICIAL_CATALOG_BASE,
) {
    try {
        val catalog = Marketplace.parse(readAsset("marketplace.json"), catalogBaseUrl)
        catalog.entries.forEach { entry ->
            val oldSha = BUNDLED_UPGRADES[entry.id]
            if (oldSha != null) {
                try {
                    val json = readAsset(bundledPackageAssetPath(entry.packageUrl))
                    Marketplace.verify(json, entry)
                    replaceBundledPackageIfExact(
                        File(dir, SourceStore.fileName(entry.id)), oldSha, json, { store.install(it, SourceStore.ORIGIN_BUNDLED) },
                    )
                } catch (_: Exception) { store.loadProblems += "${entry.name}: included update could not be checked" }
            }
            if (!prefs.getBoolean(entry.id, false)) {
                try {
                    if (entry.id !in OPTIONAL_BUNDLED_SOURCES && store.sources.value.none { it.id == entry.id }) {
                        val json = readAsset(bundledPackageAssetPath(entry.packageUrl))
                        Marketplace.verify(json, entry)
                        store.install(json, SourceStore.ORIGIN_BUNDLED)
                        selectionAfterBundledInstall(selection.state.value, entry.id)?.let { if (it != selection.state.value) selection.update(it) }
                    }
                    prefs.edit().putBoolean(entry.id, true).apply()
                } catch (_: Exception) { store.loadProblems += "${entry.name}: included plugin could not be installed" }
            }
        }
    } catch (_: Exception) { store.loadProblems += "Included source catalog could not be read" }
}

internal fun replaceBundledPackageIfExact(
    installed: File,
    expectedSha256: String,
    replacement: String,
    install: (String) -> SourceInfo,
): Boolean {
    if (!installed.isFile) return false
    val actual = MessageDigest.getInstance("SHA-256").digest(installed.readBytes())
        .joinToString("") { "%02x".format(it) }
    if (actual != expectedSha256) return false
    install(replacement)
    return true
}

/** Audible titles are only downloadable from the user's own library, so the label follows ownership and sign-in. */
internal fun audibleActionLabel(owned: Boolean, signedIn: Boolean): String = when {
    owned -> "Download"
    !signedIn -> "Sign in to download"
    else -> "Check my Audible library"
}

internal fun accountBoundaryChanged(before: String, after: String): Boolean = runCatching {
    val a = app.mybooks.sources.SourceJson.parse(before).jsonObject; val b = app.mybooks.sources.SourceJson.parse(after).jsonObject
    listOf("domains", "authentication", "execution", "coverPolicy").any { a[it] != b[it] }
}.getOrDefault(true)

/** A different origin for the same id keeps nothing signed in: the new package may be unrelated to the old one. */
internal fun sessionBoundaryChanged(before: String, after: String, oldOrigin: String?, newOrigin: String): Boolean =
    accountBoundaryChanged(before, after) || (oldOrigin ?: SourceStore.ORIGIN_UNKNOWN) != newOrigin

/** Never treat a saved audio locator as a current source response. */
internal suspend fun freshAcquisitionBook(source: DeclarativeSource, book: CatalogBook): CatalogBook {
    val seed = book.copy(audioUrl = null, audioKind = null, sourceUrl = null)
    val details = source.details(seed)
    if (AcquisitionPlanner.validateReference(details.audioUrl, details.audioKind, source.permissions.domains.toSet()) != null) return details
    return source.search(book.title).firstOrNull { it.id == book.id && it.sourceId == book.sourceId }
        ?.let { source.details(it) } ?: details
}

internal fun requireBundledAbbPackage(json: String, bundled: String, entry: app.mybooks.sources.marketplace.MarketplaceEntry) {
    require(entry.id == "audiobookbay")
    try {
        Marketplace.verify(bundled, entry)
        Marketplace.verify(json, entry)
    } catch (_: Exception) { throw SourceException.ProtectedSource("audiobookbay") }
}
