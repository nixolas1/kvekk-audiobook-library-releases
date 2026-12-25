package app.mybooks.sources.audible

import android.os.Build
import app.mybooks.sources.AcquisitionPlan
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.CatalogDetailSource
import app.mybooks.sources.CatalogSource
import app.mybooks.sources.SearchRanking
import app.mybooks.sources.SourceException
import app.mybooks.sources.SourceInfo
import app.mybooks.sources.SourcePermissions
import app.mybooks.sources.TextSanitizer
import app.mybooks.sources.auth.SecretStore
import app.mybooks.sources.normalizeQuery
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.FormBody
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.time.Instant
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/** Where each market's API hosts live. Production derives them from the market domain; tests redirect them. */
internal fun interface AudibleEndpoints {
    /** Base URL for [host] (e.g. `api.amazon.com`). */
    fun base(host: String): HttpUrl
}

private val HTTPS_ENDPOINTS = AudibleEndpoints { host -> "https://$host/".toHttpUrl() }

/**
 * Audible catalog search plus the signed-in user's library.
 *
 * Sign-in is a browser OAuth authorization-code + PKCE flow that registers this app as an Audible device
 * (protocol per the mkb79/Audible reference; see docs/development/audible-source.md). The app never sees the
 * Amazon password. Only the device registration (ADP token, device key, refresh token) is stored in [SecretStore].
 *
 * Sources: [search] returns public catalog entries with sourceId [CATALOG_SOURCE_ID]; [library] returns owned
 * books with sourceId [LIBRARY_SOURCE_ID].
 */
class AudibleSource internal constructor(
    private val secrets: SecretStore,
    client: OkHttpClient,
    private val endpoints: AudibleEndpoints,
    private val clock: () -> Instant,
    /** Device fields for the Android registration; tests pass fixed values, production passes the real `android.os.Build`. */
    private val androidDevice: AudibleDeviceMetadata = AudibleDeviceMetadata.UPSTREAM_EMULATOR,
    private val frcEnvironment: () -> AudibleProtocol.FrcEnvironment = { AudibleProtocol.FrcEnvironment("00:00", "0.0.0.0") },
) : CatalogSource, CatalogDetailSource {

    constructor(secretStore: SecretStore, client: OkHttpClient = OkHttpClient()) :
        this(secretStore, client, HTTPS_ENDPOINTS, Instant::now, systemDevice(), { systemFrcEnvironment() })

    private val http = client.newBuilder()
        .followRedirects(false).followSslRedirects(false)
        .callTimeout(30, TimeUnit.SECONDS).build()

    override val info = SourceInfo(CATALOG_SOURCE_ID, "Audible", "Audible catalog search and your Audible library (sign-in required for library).", builtIn = true)
    override val permissions = SourcePermissions(
        domains = AudibleMarkets.all.flatMap { listOf(it.loginHost, "api.amazon.${it.domain}", "api.audible.${it.domain}", it.storeHost) },
        capabilities = listOf("catalog.search", "library.read", "account.sign-in"),
    )

    val markets: List<AudibleMarket> get() = AudibleMarkets.all

    private var pending: PendingLogin? = null
    private val lock = Any()
    private val refreshMutex = Mutex()
    private val downloadMutex = Mutex()
    private val confirmedLibrary = MutableStateFlow<Set<String>?>(null)
    val confirmedLibraryIds = confirmedLibrary.asStateFlow()
    private var confirmedRegistration: Pair<String, String>? = null
    private var confirmedReleaseDates = emptyMap<String, String?>()
    private var libraryComplete = false
    private var libraryGeneration = 0L
    private val libraryLookupMutex = Mutex()

    /** Local saved rows and public catalog formats are never entitlement evidence. */
    fun libraryOwnershipConfirmed(book: CatalogBook): Boolean = synchronized(lock) {
        if (book.sourceId !in setOf(CATALOG_SOURCE_ID, LIBRARY_SOURCE_ID)) return@synchronized false
        confirmedRegistration != null && matchesSignedInMarket(book) && confirmedLibrary.value?.contains(book.id) == true
    }

    fun confirmedReleaseDate(asin: String): String? = synchronized(lock) { confirmedReleaseDates[asin] }

    /** Re-fetch after process restart/account changes; never persist an unscoped entitlement bit. */
    suspend fun ensureLibraryConfirmation() = libraryLookupMutex.withLock {
        withContext(Dispatchers.IO) {
            if (confirmedLibrary.value == null && isAuthenticated()) library()
        }
        Unit
    }
    fun libraryAbsenceConfirmed(book: CatalogBook): Boolean =
        matchesSignedInMarket(book) && libraryAbsenceConfirmed(book.id)

    private fun matchesSignedInMarket(book: CatalogBook): Boolean {
        val market = confirmedMarket() ?: return false
        val host = (book.audibleUrl ?: book.sourceUrl)?.let { runCatching { java.net.URI(it).host }.getOrNull() }
        return host == null || host.removePrefix("www.") == market.storeHost.removePrefix("www.")
    }

    fun confirmedMarket(): AudibleMarket? = synchronized(lock) { confirmedRegistration?.first?.let(AudibleMarkets::byId) }

    fun libraryAbsenceConfirmed(asin: String): Boolean = synchronized(lock) {
        confirmedRegistration != null &&
            libraryComplete && confirmedLibrary.value?.let { asin !in it } == true
    }
    private fun invalidateLibraryConfirmation(): Long = synchronized(lock) {
        confirmedLibrary.value = null; confirmedRegistration = null; libraryComplete = false; confirmedReleaseDates = emptyMap()
        ++libraryGeneration
    }

    fun isAuthenticated(): Boolean = loadCredentials() != null

    /** The signed-in market, or null. */
    fun signedInMarket(): AudibleMarket? = loadCredentials()?.let { AudibleMarkets.byId(it.marketId) }

    /** Starts a fresh PKCE session (replacing any earlier one) and returns the page to open. */
    fun beginLogin(marketId: String, profile: AudibleProfile = AudibleProfile.DEFAULT_SIGN_IN): AudibleLoginRequest {
        val market = AudibleMarkets.byId(marketId) ?: throw SourceException.Unsupported(CATALOG_SOURCE_ID, "market '$marketId'")
        val verifier = AudibleProtocol.newVerifier()
        val serial = AudibleProtocol.newSerial(profile)
        synchronized(lock) { pending = PendingLogin(market, verifier, serial, profile) }
        return AudibleLoginRequest(
            AudibleProtocol.loginUrl(market, verifier, serial, profile).toString(),
            AudibleProtocol.allowedLoginHosts(market, profile),
            AudibleProtocol.callbackHost(market, profile),
        )
    }

    /** Validates the captured callback against the pending session, then registers the device. The session is single-use. */
    suspend fun completeLogin(callbackUrl: String) {
        val session = synchronized(lock) { pending.also { pending = null } }
            ?: throw AudibleLoginException(AudibleLoginException.Reason.NO_SESSION)
        val code = AudibleProtocol.extractCode(session.market, callbackUrl, session.profile)
        // Once registration starts, finish saving its result even if the login window closes.
        withContext(NonCancellable + Dispatchers.IO) {
            val previous = loadCredentials()
            val creds = register(session, code)
            invalidateLibraryConfirmation()
            secrets.write(SECRET_KEY, creds.toJson())
            // Only after the new registration is saved: retire the one it replaces. A failed sign-in never reaches here.
            if (previous != null) deregisterSuperseded(previous)
        }
    }

    /** Best-effort `deregister_all_existing_accounts=false` for the registration a new sign-in replaced. Never throws, never touches the stored sign-in. */
    private suspend fun deregisterSuperseded(old: AudibleCredentials) {
        try {
            withTimeout(SUPERSEDED_DEREGISTER_TIMEOUT_MS) {
                val usable = if (old.expiresAtEpochSec - clock().epochSecond > 60) old else requestAccessToken(old)
                deregister(usable)
            }
        } catch (_: Exception) { /* The old device stays listed in the user's Amazon device list; it can be removed there. */ }
    }

    /** Best-effort server-side deregistration, then always forgets local credentials. */
    suspend fun logout() {
        invalidateLibraryConfirmation()
        synchronized(lock) { pending = null }
        try {
            val creds = loadCredentials()
            if (creds != null) deregister(freshCredentials(creds))
        } catch (_: Exception) { /* Local sign-out also works if the key was invalidated or the server is offline. */ }
        finally { try { invalidateLibraryConfirmation(); secrets.delete(SECRET_KEY) } finally { secrets.delete(AAX_COOLDOWN_KEY) } }
    }

    /**
     * Public catalog search in the signed-in market (US when signed out). When a result is in a series named exactly
     * like the query, one more keyword query for that result's author recovers the series' other books, which a
     * title search can miss behind unrelated matches.
     */
    override suspend fun search(query: String): List<CatalogBook> {
        val q = normalizeQuery(query)
        val market = signedInMarket() ?: AudibleMarkets.US
        val primary = catalogProducts(market, "keywords" to q)
        return expandSeries(q, market, primary)
    }

    /** Refresh an exact recording's public retail price and full publisher summary even for a saved/owned library item. */
    override suspend fun detail(book: CatalogBook): CatalogBook {
        require(book.sourceId in setOf(CATALOG_SOURCE_ID, LIBRARY_SOURCE_ID))
        if (!AudibleParsers.ASIN.matches(book.id)) return book
        val market = signedInMarket() ?: AudibleMarkets.US
        val exact = catalogProducts(market, "asins" to book.id).singleOrNull { it.id == book.id } ?: return book
        // Public price evidence never establishes account ownership or download eligibility.
        return book.copy(priceLabel = exact.priceLabel ?: book.priceLabel, preview = exact.preview ?: book.preview,
            description = TextSanitizer.bestDescription(listOf(book.description, exact.description)))
    }

    private suspend fun catalogProducts(market: AudibleMarket, param: Pair<String, String>): List<CatalogBook> =
        catalogPage(market, param, "Relevance", page = null).books

    private suspend fun catalogPage(market: AudibleMarket, param: Pair<String, String>, sort: String, page: Int?): ProductPage {
        val url = endpoints.base("api.audible.${market.domain}").newBuilder()
            .addPathSegments("1.0/catalog/products")
            .addQueryParameter(param.first, param.second)
            .addQueryParameter("num_results", CATALOG_PAGE_SIZE.toString())
            .apply { if (page != null) addQueryParameter("page", page.toString()) }
            .addQueryParameter("products_sort_by", sort)
            .addQueryParameter("response_groups", PRODUCT_GROUPS)
            .addQueryParameter("image_sizes", "500")
            .build()
        val body = execute(Request.Builder().url(url).header("Accept", "application/json").build())
        return AudibleParsers.products(body, CATALOG_SOURCE_ID, market.domain)
    }

    /**
     * Newest and forthcoming audiobooks credited to [author] in the signed-in market (US when signed out), newest first.
     * Uses the public catalog's `author` filter with `products_sort_by=-ReleaseDate`, which lists not-yet-released
     * titles before the backlist, and reads at most [MAX_RELEASE_PAGES] pages. Only books that list [author] as a
     * credited author by exact normalized name are kept, so similarly named authors, narrators and translators do
     * not leak in. `releaseDate`, narrator and ASIN come from each recording; unknown dates stay null.
     * A failure on the first page throws (nothing is claimed); a failure on a later page keeps the newer pages.
     * Coverage is only the newest [MAX_RELEASE_PAGES] * [CATALOG_PAGE_SIZE] catalog entries for the name, including
     * translated editions; older backlist is intentionally not enumerated.
     */
    suspend fun newAudioByAuthor(author: String): List<CatalogBook> {
        val name = normalizeQuery(author)
        val wanted = SearchRanking.normalize(name)
        if (wanted.isEmpty()) throw SourceException.InvalidQuery("Enter an author to look up")
        val market = signedInMarket() ?: AudibleMarkets.US
        val all = LinkedHashMap<String, CatalogBook>()
        for (page in 1..MAX_RELEASE_PAGES) {
            val result = try { catalogPage(market, "author" to name, "-ReleaseDate", page) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (page == 1) throw e else break }
            result.books.filter { book -> creditedAuthors(book).any { SearchRanking.normalize(it) == wanted } }
                .forEach { all.putIfAbsent(it.id, it) }
            val total = result.totalResults
            if (result.rawCount < CATALOG_PAGE_SIZE || (total != null && total <= page * CATALOG_PAGE_SIZE)) break
        }
        return all.values.toList()
    }

    private fun creditedAuthors(book: CatalogBook): List<String> = book.author.split(", ").map(String::trim).filter { it.isNotEmpty() }

    private fun seriesKey(series: String?): String = SearchRanking.withoutLeadingArticle(SearchRanking.normalize(SearchRanking.seriesName(series)))

    /** At most one extra request; any failure other than cancellation keeps the primary results. */
    private suspend fun expandSeries(query: String, market: AudibleMarket, primary: List<CatalogBook>): List<CatalogBook> {
        val target = SearchRanking.withoutLeadingArticle(SearchRanking.normalize(query))
        if (target.isEmpty()) return primary
        val author = primary.asSequence().filter { seriesKey(it.series) == target }
            .mapNotNull { firstAuthor(it.author) }.firstOrNull() ?: return primary
        return try {
            val extra = catalogProducts(market, "keywords" to normalizeQuery(author)).filter { seriesKey(it.series) == target }
            if (extra.isEmpty()) primary
            else SearchRanking.rankAll(query, (primary + extra).distinctBy { it.sourceId to it.id })
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { primary }
    }

    private fun firstAuthor(authors: String): String? =
        authors.split(Regex("\\s*(?:[;&,]|\\band\\b)\\s*", RegexOption.IGNORE_CASE)).map(String::trim)
            .firstOrNull()?.takeIf { it.isNotEmpty() && !it.equals("unknown author", ignoreCase = true) }

    /**
     * Real genre browse: resolves [topic] against the market's category tree (fetched once per market, in memory) and
     * lists that category in Audible's order. Falls back to keyword [search] when the tree can't be read or has no match.
     */
    override suspend fun browse(topic: String): List<CatalogBook> {
        val t = normalizeQuery(topic)
        val market = signedInMarket() ?: AudibleMarkets.US
        val category = try { AudibleCategories.match(t, categories(market)) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        ?: throw SourceException.Unsupported(info.id, "this topic")
        return catalogProducts(market, "category_id" to category.id)
    }

    override suspend fun topics(): List<app.mybooks.sources.BrowseTopic> {
        val market = signedInMarket() ?: AudibleMarkets.US
        return categories(market).filter { it.ancestors.size <= 1 }.map {
            app.mybooks.sources.BrowseTopic(info.id, "${market.id}:${it.id}", it.name, kind = "category")
        }.distinctBy { it.id }
    }
    override suspend fun browseTopic(topic: app.mybooks.sources.BrowseTopic): List<CatalogBook> {
        val market = signedInMarket() ?: AudibleMarkets.US
        require(topic.sourceId == info.id && topic.id.startsWith("${market.id}:")) { "Audible marketplace changed" }
        val category = categories(market).firstOrNull { "${market.id}:${it.id}" == topic.id }
            ?: throw SourceException.Unsupported(info.id, "this category")
        return catalogProducts(market, "category_id" to category.id)
    }

    private val categoryCache = HashMap<String, List<AudibleCategories.Node>>()
    private val categoryMutex = Mutex()

    private suspend fun categories(market: AudibleMarket): List<AudibleCategories.Node> = categoryMutex.withLock {
        categoryCache[market.id] ?: run {
            val url = endpoints.base("api.audible.${market.domain}").newBuilder().addPathSegments("1.0/catalog/categories").build()
            AudibleCategories.parse(execute(Request.Builder().url(url).header("Accept", "application/json").build()))
                .also { categoryCache[market.id] = it }
        }
    }

    /** The signed-in user's owned books (sourceId [LIBRARY_SOURCE_ID]). */
    suspend fun library(): List<CatalogBook> {
        val generation = invalidateLibraryConfirmation()
        val creds = loadCredentials() ?: throw SourceException.AuthRequired(401)
        val market = AudibleMarkets.byId(creds.marketId) ?: throw SourceException.AuthRequired(401)
        val all = LinkedHashMap<String, CatalogBook>()
        var rowsReliable = true
        var rowsSeen = 0
        var expectedRows: Int? = null
        for (page in 1..MAX_LIBRARY_PAGES) {
            val url = endpoints.base("api.audible.${market.domain}").newBuilder()
                .addPathSegments("1.0/library")
                .addQueryParameter("num_results", LIBRARY_PAGE_SIZE.toString())
                .addQueryParameter("page", page.toString())
                .addQueryParameter("response_groups", PRODUCT_GROUPS)
                .addQueryParameter("image_sizes", "500")
                .addQueryParameter("sort_by", "-PurchaseDate")
                .build()
            val path = url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
            val headers = AudibleProtocol.signedHeaders("GET", path, "", creds, clock())
            val req = Request.Builder().url(url).header("Accept", "application/json")
                .apply { headers.forEach { (k, v) -> header(k, v) } }.build()
            val reply = try { execute(req) } catch (e: SourceException.AuthRequired) {
                invalidateLibraryConfirmation(); secrets.delete(SECRET_KEY)
                throw e
            }
            val parsed = AudibleParsers.products(reply, LIBRARY_SOURCE_ID, market.domain)
            parsed.books.forEach { all.putIfAbsent(it.id, it) }
            rowsSeen += parsed.rawCount
            parsed.totalResults?.let { total ->
                if (expectedRows != null && expectedRows != total) rowsReliable = false
                expectedRows = total
            }
            rowsReliable = rowsReliable && parsed.books.size == parsed.rawCount && all.size == rowsSeen
            if (parsed.rawCount < LIBRARY_PAGE_SIZE) {
                val current = loadCredentials()
                synchronized(lock) {
                    if (generation == libraryGeneration &&
                        current?.marketId == creds.marketId && current?.devicePrivateKey == creds.devicePrivateKey) {
                        libraryComplete = rowsReliable && (expectedRows == null || expectedRows == rowsSeen)
                        confirmedRegistration = creds.marketId to creds.devicePrivateKey
                        confirmedReleaseDates = all.mapValues { it.value.releaseDate }
                        confirmedLibrary.value = all.keys.toSet()
                    }
                }
                break
            }
        }
        synchronized(lock) {
            val current = loadCredentials()
            if (generation == libraryGeneration && current?.marketId == creds.marketId && current?.devicePrivateKey == creds.devicePrivateKey) {
                confirmedRegistration = creds.marketId to creds.devicePrivateKey
                confirmedReleaseDates = all.mapValues { it.value.releaseDate }
                confirmedLibrary.value = all.keys.toSet()
            }
        }
        return all.values.toList()
    }

    /** Resolves owned titles to an opaque locator; the core requests the licence and prepares playable audio. */
    suspend fun resolve(book: CatalogBook): AcquisitionPlan {
        if (!AudibleParsers.ASIN.matches(book.id)) return AcquisitionPlan.Unavailable("This title has no valid Audible ID.", retryable = false)
        return when (book.sourceId) {
            LIBRARY_SOURCE_ID ->
                if (!isAuthenticated()) AcquisitionPlan.Unavailable("Sign in to Audible to access this title.", retryable = true)
                else AcquisitionPlan.Ready(
                    listOf(app.mybooks.sources.TransferItem.ProtectedAudio(LIBRARY_SOURCE_ID, "audible:${book.id}")),
                    "audible:${book.id}",
                )
            CATALOG_SOURCE_ID -> {
                val market = signedInMarket() ?: AudibleMarkets.US
                AcquisitionPlan.ExternalAction("https://${market.storeHost}/pd/${book.id}", "Open on Audible")
            }
            else -> AcquisitionPlan.Unavailable("Not an Audible title.", retryable = false)
        }
    }

    /** Metadata-only preflight: never requests a licence, activation or audio URL. */
    suspend fun downloadInfo(asin: String, enhanced: Boolean, allowAacLc: Boolean = false): AudibleDownloadInfo {
        if (!AudibleParsers.ASIN.matches(asin)) throw AudibleDownloadException(AudibleDownloadException.Reason.INVALID_ID)
        val credentials = loadCredentials() ?: throw AudibleDownloadException(AudibleDownloadException.Reason.SIGN_IN_REQUIRED)
        val market = AudibleMarkets.byId(credentials.marketId) ?: throw AudibleDownloadException(AudibleDownloadException.Reason.SIGN_IN_REQUIRED)
        val url = endpoints.base("api.audible.${market.domain}").newBuilder()
            .addPathSegments("1.0/content/$asin/metadata")
            .addQueryParameter("response_groups", "content_reference")
            .addQueryParameter("quality", "High")
            .addQueryParameter("drm_type", if (enhanced) "Widevine" else "Adrm").build()
        val path = url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
        val body = execute(Request.Builder().url(url).header("Accept", "application/json").apply {
            AudibleProtocol.signedHeaders("GET", path, "", credentials, clock()).forEach { (name, value) -> header(name, value) }
        }.build())
        return AudibleDownloadInfo.parse(body, asin, enhanced, allowAacLc)
    }

    /**
     * Requests a download licence for an owned title and returns the transient URL plus AAXC key/IV.
     * Protocol per mkb79/Audible and audible-cli: signed `POST content/<asin>/licenserequest`; the reply's
     * `license_response` voucher is AES-CBC encrypted under SHA-256(deviceType + serial + customerId + asin).
     * Throttling falls back to classic AAX. A registration-bound one-hour cooldown is stored encrypted;
     * download URLs and keys are returned only to the core's encrypted temporary cache. Never log them.
     *
     * @throws AudibleDownloadException for safe, presentable failures (including [AudibleDownloadException.Reason.RESIGN_IN_REQUIRED]
     *   for sign-ins stored before the device serial and customer id were kept)
     * @throws SourceException for network, rate-limit and auth failures
     */
    suspend fun requestDownload(asin: String): AudibleDownload = downloadMutex.withLock { requestDownloadLocked(asin) }

    /** Current registration binding for app-private offline licenses; no network or credential export. */
    fun widevineAccountScope(): String? = loadCredentials()?.let(AudibleWidevine::accountScope)

    /** Native protected acquisition. Unsupported formats fall back to [requestDownload]; denials do not. */
    suspend fun requestWidevineDownload(asin: String): AudibleWidevineDownload? = downloadMutex.withLock {
        if (!AudibleParsers.ASIN.matches(asin)) throw AudibleDownloadException(AudibleDownloadException.Reason.INVALID_ID)
        val credentials = loadCredentials() ?: throw AudibleDownloadException(AudibleDownloadException.Reason.SIGN_IN_REQUIRED)
        if (credentials.deviceType != AudibleProtocol.ANDROID_DEVICE_TYPE) return@withLock null
        val scope = AudibleWidevine.accountScope(credentials)
            ?: throw AudibleDownloadException(AudibleDownloadException.Reason.RESIGN_IN_REQUIRED)
        val response = try {
            executeWidevine(asin, "licenserequest", AudibleWidevine.requestBody(), credentials, AudibleWidevine.MAX_OFFER_BODY)
        } catch (error: SourceException.BadStatus) {
            if (error.httpStatus == 404) return@withLock null
            throw error
        }
        AudibleWidevine.parseOffer(response, asin, scope)
    }

    /** Relays a native CDM challenge and returns its opaque license; content keys remain in MediaDrm. */
    suspend fun requestWidevineLicense(asin: String, challenge: ByteArray, expectedAccountScope: String? = null): ByteArray = downloadMutex.withLock {
        if (!AudibleParsers.ASIN.matches(asin)) throw AudibleDownloadException(AudibleDownloadException.Reason.INVALID_ID)
        val body = AudibleWidevine.licenseBody(challenge)
        val credentials = loadCredentials() ?: throw AudibleDownloadException(AudibleDownloadException.Reason.SIGN_IN_REQUIRED)
        val scope = AudibleWidevine.accountScope(credentials)
            ?: throw AudibleDownloadException(AudibleDownloadException.Reason.RESIGN_IN_REQUIRED)
        if (expectedAccountScope != null && expectedAccountScope != scope) throw SourceException.AuthRequired(401)
        AudibleWidevine.parseLicense(executeWidevine(asin, "drmlicense", body, credentials, AudibleWidevine.MAX_LICENSE_BODY))
    }

    private suspend fun executeWidevine(asin: String, endpoint: String, body: String,
        credentials: AudibleCredentials, maxBody: Long): String {
        val market = AudibleMarkets.byId(credentials.marketId)
            ?: throw AudibleDownloadException(AudibleDownloadException.Reason.SIGN_IN_REQUIRED)
        val url = endpoints.base("api.audible.${market.domain}").newBuilder()
            .addPathSegments("1.0/content/$asin/$endpoint").build()
        val headers = AudibleProtocol.signedHeaders("POST", url.encodedPath, body, credentials, clock())
        val request = Request.Builder().url(url).header("Accept", "application/json")
            .apply { headers.forEach { (key, value) -> header(key, value) } }
            .post(body.toRequestBody(JSON)).build()
        return suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, error: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(SourceException.Network(IOException("Audible connection failed")))
                }
                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            val text = when (response.code) {
                                200 -> {
                                    val input = response.body?.source() ?: throw SourceException.SourceChanged("empty reply")
                                    input.request(maxBody + 1)
                                    if (input.buffer.size > maxBody) throw SourceException.SourceChanged("reply too large")
                                    input.buffer.readUtf8()
                                }
                                401, 403 -> throw SourceException.AuthRequired(response.code)
                                429 -> throw SourceException.RateLimited(response.header("Retry-After")?.toIntOrNull())
                                in 300..399 -> throw SourceException.SourceChanged("unexpected redirect")
                                else -> throw SourceException.BadStatus(response.code)
                            }
                            if (continuation.isActive) continuation.resume(text)
                        } catch (error: Exception) {
                            val safe = if (error is IOException) SourceException.Network(IOException("Audible connection failed")) else error
                            if (continuation.isActive) continuation.resumeWithException(safe)
                        }
                    }
                }
            })
        }
    }

    private suspend fun requestDownloadLocked(asin: String): AudibleDownload {
        if (!AudibleParsers.ASIN.matches(asin)) throw AudibleDownloadException(AudibleDownloadException.Reason.INVALID_ID)
        val creds = loadCredentials() ?: throw AudibleDownloadException(AudibleDownloadException.Reason.SIGN_IN_REQUIRED)
        val serial = creds.deviceSerial
        val customerId = creds.customerId
        if (serial == null || customerId == null) throw AudibleDownloadException(AudibleDownloadException.Reason.RESIGN_IN_REQUIRED)
        val market = AudibleMarkets.byId(creds.marketId) ?: throw AudibleDownloadException(AudibleDownloadException.Reason.SIGN_IN_REQUIRED)
        // A denial applies to this registration. Avoid hammering the licence endpoint when the
        // user queues several books; keep trying the separately authenticated AAX route for one hour.
        val cooldown = runCatching { secrets.read(AAX_COOLDOWN_KEY)?.let(::JSONObject) }.getOrNull()
            ?.takeIf { it.optString("serial") == serial && it.optLong("until") > clock().epochSecond }
        val deniedTitles = cooldown?.optJSONArray("denied")?.let { values ->
            (0 until values.length()).map { values.optString(it) }.filter(AudibleParsers.ASIN::matches)
        }.orEmpty()
        var unavailableAax: AudibleDownloadException? = null
        if (cooldown != null) {
            try { return AudibleAax(http, endpoints, clock).download(asin, creds) }
            catch (e: AudibleDownloadException) {
                // A different title (e.g. Plus/podcast) can have different rights. Let its standard
                // route try once if AAX cannot serve it; never re-request a title already throttled.
                if (e.reason != AudibleDownloadException.Reason.AAX_UNAVAILABLE || asin in deniedTitles) throw e
                unavailableAax = e
            }
        }
        val url = endpoints.base("api.audible.${market.domain}").newBuilder()
            .addPathSegments("1.0/content/$asin/licenserequest").build()
        val androidProfile = creds.deviceType == AudibleProtocol.ANDROID_DEVICE_TYPE
        val body = JSONObject().apply {
            if (androidProfile) {
                put("supported_media_features", JSONObject().put("drm_types", JSONArray(listOf("Adrm", "Mpeg")))
                    .put("codecs", JSONArray(listOf("mp4a.40.2"))).put("chapter_titles_type", "Tree")
                    .put("previews", false).put("catalog_samples", false))
                put("spatial", false); put("tenant_id", "Audible")
            } else put("supported_drm_types", JSONArray(listOf("Mpeg", "Adrm")))
        }
            .put("quality", "High")
            .put("consumption_type", "Download")
            .put("response_groups", "last_position_heard,pdf_url,content_reference" + if (androidProfile) ",chapter_info" else "")
            .toString()
        val path = url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
        val headers = AudibleProtocol.signedHeaders("POST", path, body, creds, clock())
        val req = Request.Builder().url(url).header("Accept", "application/json")
            .apply {
                // Libation's Android request uses the signature alone; never label it as an iPhone.
                if (!androidProfile) {
                    header("User-Agent", AudibleProtocol.API_USER_AGENT)
                    header("X-Amzn-RequestId", AudibleProtocol.newRequestId())
                    header("X-ADP-SW", "37801821"); header("X-ADP-Transport", "WIFI"); header("X-ADP-LTO", "120")
                    header("X-Device-Type-Id", AudibleProtocol.DEVICE_TYPE); header("device_idiom", "phone")
                }
            }
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .post(body.toRequestBody(JSON)).build()
        val reply = try { execute(req) } catch (e: SourceException.AuthRequired) {
            // 401 = the device signature was not accepted; 403 = this account may not license the title. Keep the sign-in either way.
            throw if (e.httpStatus == 403) AudibleDownloadException(AudibleDownloadException.Reason.NOT_OWNED) else e
        }
        return try {
            AudibleLicense.parse(reply, asin, creds.deviceType ?: AudibleProtocol.DEVICE_TYPE, serial, customerId)
        } catch (e: AudibleDownloadException) {
            // Explicit eligibility/ownership denials and broken vouchers are not retried.
            if (e.reason != AudibleDownloadException.Reason.THROTTLED) throw e
            secrets.write(AAX_COOLDOWN_KEY, JSONObject().put("serial", serial)
                .put("until", cooldown?.optLong("until") ?: (clock().epochSecond + 3600))
                .put("denied", JSONArray((deniedTitles + asin).distinct().takeLast(256))).toString())
            if (unavailableAax != null) throw unavailableAax
            AudibleAax(http, endpoints, clock).download(asin, creds)
        }
    }

    // -- registration / tokens --------------------------------------------------------------------------

    private suspend fun register(s: PendingLogin, code: String): AudibleCredentials {
        val m = s.market
        val body = AudibleProtocol.registrationBody(s.profile, m, s.serial, s.verifier, code, androidDevice, frcEnvironment())
        val url = endpoints.base("api.amazon.${m.domain}").newBuilder().addPathSegments("auth/register").build()
        val req = Request.Builder().url(url).post(body.toString().toRequestBody(JSON)).build()
        val text = try { execute(req) } catch (e: SourceException.AuthRequired) {
            throw AudibleLoginException(AudibleLoginException.Reason.REJECTED)
        } catch (e: SourceException.BadStatus) {
            throw AudibleLoginException(AudibleLoginException.Reason.REJECTED)
        }
        return parseRegistration(m.id, text, clock(), s.serial, s.profile.deviceType)
    }

    private suspend fun refresh(creds: AudibleCredentials): AudibleCredentials {
        val renewed = try { requestAccessToken(creds) }
        catch (e: SourceException.AuthRequired) { invalidateLibraryConfirmation(); secrets.delete(SECRET_KEY); throw e }
        catch (e: SourceException.BadStatus) {
            if (e.httpStatus == 400) { invalidateLibraryConfirmation(); secrets.delete(SECRET_KEY); throw SourceException.AuthRequired(401) }
            throw e
        }
        return renewed.also { secrets.write(SECRET_KEY, it.toJson()) }
    }

    /** Exchanges the refresh token for a new access token. Persists nothing, so it is safe for a superseded registration too. */
    private suspend fun requestAccessToken(creds: AudibleCredentials): AudibleCredentials {
        val m = AudibleMarkets.byId(creds.marketId) ?: throw SourceException.AuthRequired(401)
        val (appName, appVersion) = AudibleProtocol.refreshApp(creds.deviceType)
        val form = FormBody.Builder()
            .add("app_name", appName).add("app_version", appVersion)
            .add("source_token", creds.refreshToken)
            .add("requested_token_type", "access_token").add("source_token_type", "refresh_token").build()
        val url = endpoints.base("api.amazon.${m.domain}").newBuilder().addPathSegments("auth/token").build()
        val text = execute(Request.Builder().url(url).post(form).build())
        val j = try { JSONObject(text) } catch (e: JSONException) { throw SourceException.SourceChanged("not JSON", e) }
        val access = j.optString("access_token")
        val ttl = j.optString("expires_in").toLongOrNull()
        if (access.isEmpty() || ttl == null) throw SourceException.SourceChanged("token refresh reply malformed")
        return creds.copy(accessToken = access, expiresAtEpochSec = clock().epochSecond + ttl)
    }

    /** Returns credentials whose access token is valid for at least a minute, refreshing (serialised) if needed. */
    private suspend fun freshCredentials(creds: AudibleCredentials): AudibleCredentials = refreshMutex.withLock {
        val current = loadCredentials() ?: throw SourceException.AuthRequired(401)
        if (current.expiresAtEpochSec - clock().epochSecond > 60) current else refresh(current)
    }

    private suspend fun deregister(creds: AudibleCredentials) {
        val m = AudibleMarkets.byId(creds.marketId) ?: return
        val url = endpoints.base("api.amazon.${m.domain}").newBuilder().addPathSegments("auth/deregister").build()
        val body = JSONObject().put("deregister_all_existing_accounts", false).toString().toRequestBody(JSON)
        execute(Request.Builder().url(url).header("x-amz-access-token", creds.accessToken).post(body).build())
    }

    // -- plumbing -------------------------------------------------------------------------------------

    /** Runs [req]; returns the body of a 200 reply. Errors never include URLs, headers or bodies. */
    private suspend fun execute(req: Request): String = withContext(Dispatchers.IO) {
        try {
            http.newCall(req).execute().use { resp ->
                when (resp.code) {
                    200 -> {
                        val src = resp.body?.source() ?: throw SourceException.SourceChanged("empty reply")
                        src.request(MAX_BODY + 1)
                        if (src.buffer.size > MAX_BODY) throw SourceException.SourceChanged("reply too large")
                        src.buffer.readUtf8()
                    }
                    401, 403 -> throw SourceException.AuthRequired(resp.code)
                    429 -> throw SourceException.RateLimited(resp.header("Retry-After")?.toIntOrNull())
                    in 300..399 -> throw SourceException.SourceChanged("unexpected redirect")
                    else -> throw SourceException.BadStatus(resp.code)
                }
            }
        } catch (e: IOException) {
            throw SourceException.Network(IOException(e.javaClass.simpleName))
        }
    }

    private fun loadCredentials(): AudibleCredentials? = try {
        secrets.read(SECRET_KEY)?.let(::credentialsFromJson)
    } catch (_: IllegalStateException) { null }

    companion object {
        const val CATALOG_SOURCE_ID = "audible"
        const val LIBRARY_SOURCE_ID = "audible.owned"
        private const val SECRET_KEY = "audible.registration.v1"
        private const val AAX_COOLDOWN_KEY = "audible.aax-cooldown.v1"
        private const val PRODUCT_GROUPS = "contributors,media,product_attrs,product_desc,series,rating,sample,price"
        private const val CATALOG_PAGE_SIZE = 50
        private const val LIBRARY_PAGE_SIZE = 200
        private const val MAX_LIBRARY_PAGES = 25
        private const val MAX_RELEASE_PAGES = 2
        private const val MAX_BODY = 8L * 1024 * 1024
        private val JSON = "application/json; charset=utf-8".toMediaType()

        private const val SUPERSEDED_DEREGISTER_TIMEOUT_MS = 10_000L

        /** The real device's `android.os.Build`, for the Android registration. Read once at construction, never logged. */
        private fun systemDevice() = AudibleDeviceMetadata.fromBuild(
            Build.FINGERPRINT.orEmpty(), Build.VERSION.SDK_INT, Build.MODEL.orEmpty(), Build.MANUFACTURER.orEmpty(),
            Build.PRODUCT.orEmpty(), Build.HARDWARE.orEmpty(),
        )

        private fun systemFrcEnvironment() = AudibleProtocol.FrcEnvironment(
            AudibleProtocol.formatOffset(TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000), localIpAddress(),
        )

        /** Upstream order: routable addresses before link/site/unique-local ones, IPv6 before IPv4. */
        private fun localIpAddress(): String = try {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }.filter { !it.isLoopbackAddress && !it.isAnyLocalAddress }
                .sortedWith(compareByDescending<InetAddress> {
                    !it.isLinkLocalAddress && !it.isSiteLocalAddress && !(it is Inet6Address && (it.address[0].toInt() and 0xfe) == 0xfc)
                }.thenByDescending { it is Inet6Address })
                .firstOrNull()?.hostAddress?.substringBefore('%') ?: "0.0.0.0"
        } catch (_: Exception) { "::" }

        internal fun parseRegistration(marketId: String, text: String, now: Instant, sentSerial: String? = null, sentDeviceType: String? = null): AudibleCredentials = try {
            val success = JSONObject(text).getJSONObject("response").getJSONObject("success")
            val tokens = success.getJSONObject("tokens")
            val ext = success.optJSONObject("extensions")
            val deviceInfo = ext?.optJSONObject("device_info")
            val customerInfo = ext?.optJSONObject("customer_info")
            val dms = tokens.getJSONObject("mac_dms")
            val bearer = tokens.getJSONObject("bearer")
            AudibleCredentials(
                marketId = marketId,
                adpToken = dms.getString("adp_token").also { require(it.isNotEmpty()) },
                devicePrivateKey = dms.getString("device_private_key").also { require(it.isNotEmpty()) },
                accessToken = bearer.getString("access_token"),
                refreshToken = bearer.getString("refresh_token").also { require(it.isNotEmpty()) },
                expiresAtEpochSec = now.epochSecond + bearer.get("expires_in").toString().toLong(),
                deviceSerial = deviceInfo?.optString("device_serial_number")?.takeIf { it.isNotEmpty() } ?: sentSerial,
                customerId = customerInfo?.optString("user_id")?.takeIf { it.isNotEmpty() },
                deviceType = deviceInfo?.optString("device_type")?.takeIf { it.isNotEmpty() } ?: sentDeviceType,
            )
        } catch (e: Exception) { // JSONException, NumberFormatException, IllegalArgumentException
            throw AudibleLoginException(AudibleLoginException.Reason.BAD_RESPONSE)
        }

        private fun AudibleCredentials.toJson() = JSONObject()
            .put("market", marketId).put("adp", adpToken).put("key", devicePrivateKey)
            .put("access", accessToken).put("refresh", refreshToken).put("exp", expiresAtEpochSec)
            .apply {
                deviceSerial?.let { put("serial", it) }
                customerId?.let { put("cid", it) }
                deviceType?.let { put("dtype", it) }
            }.toString()

        private fun credentialsFromJson(s: String): AudibleCredentials? = try {
            val j = JSONObject(s)
            AudibleCredentials(j.getString("market"), j.getString("adp"), j.getString("key"), j.getString("access"), j.getString("refresh"), j.getLong("exp"),
                j.optString("serial").ifEmpty { null }, j.optString("cid").ifEmpty { null }, j.optString("dtype").ifEmpty { null })
        } catch (_: JSONException) { null }
    }
}
