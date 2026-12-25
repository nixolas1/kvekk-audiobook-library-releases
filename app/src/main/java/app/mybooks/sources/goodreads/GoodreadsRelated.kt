package app.mybooks.sources.goodreads

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.SourceJson
import app.mybooks.sources.catalogWorkKey
import app.mybooks.sources.detailSearchTitle
import app.mybooks.sources.normalizedMetadata
import app.mybooks.sources.sameDetailWork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.jsoup.Jsoup
import java.io.File
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Serializable
data class GoodreadsRelatedResult(val books: List<CatalogBook>, val checkedAt: Long = 0, val stale: Boolean = false, val warning: String? = null,
    /** Goodreads page for the seed book, offered when recommendations could not be loaded automatically. */
    val openUrl: String? = null)

/** Public AppSync configuration only: never cookies, account data or challenge tokens. */
@Serializable
private data class PublicConfig(val endpoint: String, val apiKey: String, val savedAt: Long = 0)

/**
 * Native, metadata-only Goodreads adapter. The public site configuration is persisted under [cacheDir] so a cold launch
 * does not re-scrape Goodreads; a GraphQL 401/403 invalidates it. AWS WAF challenges (HTTP 202) are never solved or
 * waited out: they produce an honest warning, a cooldown for automatic requests, and a link to open Goodreads directly.
 */
class GoodreadsRelated(
    private val cacheDir: File,
    private val search: suspend (String) -> List<CatalogBook>,
    client: OkHttpClient = OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).build(),
    private val origin: String = "https://www.goodreads.com",
    private val clock: () -> Long = System::currentTimeMillis,
    private val allowTestEndpoint: Boolean = false,
) {
    /** Redirects are followed manually so they can be restricted to the original origin. */
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val configFile = File(cacheDir, "config.json")
    private val originUrl = origin.toHttpUrl()
    private val lock = Mutex()
    private var config: Pair<String, String>? = null
    private var retryAt = 0L
    private var challengeAt = 0L
    private var challengedInLoad = false
    private val generation = AtomicLong(0)
    private var lastKey: String? = null
    private var lastResult: GoodreadsRelatedResult? = null

    suspend fun load(seed: CatalogBook, force: Boolean = false): GoodreadsRelatedResult = withContext(Dispatchers.IO) {
        val requestedGeneration = generation.get()
        lock.withLock {
            challengedInLoad = false
            val key = catalogWorkKey(seed) + "|" + (legacyId(seed) ?: "")
            // Concurrent refreshes share the response produced after they started waiting.
            if (lastKey == key && lastResult != null && generation.get() > requestedGeneration) return@withLock lastResult!!
            val open = openUrl(seed)
            val file = File(cacheDir, MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) } + ".json")
            val cached = runCatching {
                val saved = Json.decodeFromString<GoodreadsRelatedResult>(file.readText())
                saved.copy(books = saved.books.map { it.normalizedMetadata() }, openUrl = open)
            }.getOrNull()
            if (!force && cached != null && clock() - cached.checkedAt in 0 until TTL) return@withLock cached
            try {
                check(clock() >= retryAt) { "Goodreads is rate limited. Try again later." }
                // A WAF challenge pauses automatic requests; an explicit refresh may try once more.
                check(force || clock() >= challengeAt) { CHALLENGE_MESSAGE }
                val id = legacyId(seed) ?: match(seed)
                val book = graphql("query(\$id:Int!){getBookByLegacyId(legacyId:\$id){id}}", buildJsonObject { put("id", id.toInt()) })["getBookByLegacyId"]?.jsonObject
                val kca = book?.get("id")?.jsonPrimitive?.contentOrNull ?: error("This book could not be found on Goodreads.")
                val data = graphql(SIMILAR_QUERY, buildJsonObject { put("id", kca); put("pagination", buildJsonObject { put("limit", 20) }) })
                val books = parseSimilar(data)
                val result = GoodreadsRelatedResult(books, clock(), openUrl = open)
                runCatching { cacheDir.mkdirs(); val temp = File(cacheDir, file.name + ".tmp"); temp.writeText(Json.encodeToString(result)); check(temp.renameTo(file)) }
                lastKey = key; lastResult = result; generation.incrementAndGet()
                result
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                // Only a challenge that actually reaches the listener pauses automatic requests; an explicit refresh may retry.
                if (e is Challenge) challengeAt = clock() + CHALLENGE_COOLDOWN
                (cached ?: GoodreadsRelatedResult(emptyList())).copy(stale = cached != null, openUrl = open,
                    warning = e.message?.takeIf { it.startsWith("Goodreads") || it.startsWith("This book") } ?: "Goodreads recommendations are unavailable. Try again later.").also { result ->
                        // Share failures with requests already waiting, but allow a later explicit retry.
                        lastKey = key; lastResult = result; generation.incrementAndGet()
                    }
            }
        }
    }

    private suspend fun match(seed: CatalogBook): String {
        val key = catalogWorkKey(seed)
        check(key.startsWith("work:")) { "This book needs a known title and author to match Goodreads safely." }
        val matches = search("${detailSearchTitle(seed)} ${seed.author}".take(200)).filter { sameDetailWork(seed, it) }.mapNotNull(::legacyId).distinct()
        check(matches.size == 1) { "This book could not be matched unambiguously on Goodreads." }
        return matches.single()
    }

    /** Follows at most [MAX_REDIRECTS] hops, only for GET and only when they stay on the original origin. */
    private suspend fun fetch(url: String, body: String? = null, apiKey: String? = null): String {
        val start = url.toHttpUrl()
        var target = start
        repeat(MAX_REDIRECTS + 1) {
            val reply = send(target, body, apiKey)
            when (reply.code) {
                in REDIRECT_STATUSES -> {
                    val next = reply.location?.let { target.resolve(it) }
                    check(body == null && next != null && next.scheme == start.scheme && next.host == start.host && next.port == start.port && next.username.isEmpty() && next.password.isEmpty()) {
                        "Goodreads redirected somewhere unexpected. Try again later."
                    }
                    target = next
                }
                429 -> {
                    retryAt = clock() + (reply.retryAfter?.toLongOrNull()?.coerceIn(60, 86400) ?: 300) * 1000
                    throw RateLimited()
                }
                401, 403 -> throw ConfigExpired()
                // AWS WAF challenge: never solved or retried here.
                202 -> throw Challenge()
                200 -> return reply.body ?: error("Empty response")
                else -> error("Goodreads is unavailable (HTTP ${reply.code}). Try again later.")
            }
        }
        error("Goodreads redirected too many times. Try again later.")
    }

    private class Reply(val code: Int, val location: String?, val retryAfter: String?, val body: String?)

    /** One documented request with standard public headers. Bodies are read only for successful responses and always size-capped. */
    private suspend fun send(url: HttpUrl, body: String?, apiKey: String?): Reply {
        val request = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", if (body != null) "application/json" else "text/html,application/xhtml+xml")
            .header("Accept-Language", "en-US,en;q=0.9")
        if (body != null) request.post(body.toRequestBody("application/json".toMediaType()))
        if (apiKey != null) request.header("x-api-key", apiKey)
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request.build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching { response.use { response ->
                        var text: String? = null
                        if (response.code == 200) {
                            val source = response.body?.source() ?: error("Empty response")
                            source.request(4L * 1024 * 1024 + 1)
                            check(source.buffer.size <= 4L * 1024 * 1024) { "Response too large" }
                            val bytes = source.buffer.readByteArray()
                            check(bytes.size <= 4 * 1024 * 1024) { "Response too large" }
                            text = bytes.toString(Charsets.UTF_8)
                        }
                        Reply(response.code, response.header("Location"), response.header("Retry-After"), text)
                    } }
                    if (continuation.isActive) result.fold(continuation::resume, continuation::resumeWithException)
                }
            })
        }
    }

    private class ConfigExpired : Exception()
    private class RateLimited : Exception("Goodreads is rate limited. Try again later.")
    private class Challenge : Exception(CHALLENGE_MESSAGE)

    /** Previously persisted public configuration, trusted only when it matches the real Goodreads AppSync shape. */
    private fun persistedConfig(): PublicConfig? = runCatching { Json.decodeFromString<PublicConfig>(configFile.readText()) }.getOrNull()
        ?.takeIf { trusted(it.endpoint) && trustedKey(it.apiKey) }

    private suspend fun configuration(): Pair<String, String> {
        config?.let { return it }
        persistedConfig()?.takeIf { clock() - it.savedAt in 0 until CONFIG_TTL }?.let { saved ->
            return (saved.endpoint to saved.apiKey).also { pair -> config = pair }
        }
        if (challengedInLoad) throw Challenge()
        val fresh = try { scrape() }
            catch (e: CancellationException) { throw e }
            // A rate limit on the public page is respected rather than worked around.
            catch (e: RateLimited) { throw e }
            // When the public page is gated or unreachable an older public configuration may still work; GraphQL rejects a dead key below.
            catch (e: Exception) {
                if (e is Challenge) challengedInLoad = true
                return persistedConfig()?.let { (it.endpoint to it.apiKey).also { pair -> config = pair } } ?: throw e
            }
        writeConfig(fresh)
        return fresh.also { config = it }
    }

    /** Reads the public AppSync endpoint and API key from the public site; a gated page is reported, never worked around. */
    private suspend fun scrape(): Pair<String, String> {
        val doc = Jsoup.parse(fetch(originUrl.resolve("/giveaway")?.toString() ?: "$origin/giveaway"))
        val root = SourceJson.parse(doc.selectFirst("script#__NEXT_DATA__")?.data() ?: error("Missing public configuration")).jsonObject
        val key = root["props"]?.jsonObject?.get("pageProps")?.jsonObject?.get("apiKey")?.jsonPrimitive?.contentOrNull?.takeIf(::trustedKey) ?: error("Missing public configuration")
        val path = doc.select("script[src]").map { it.attr("src") }.firstOrNull { APP_BUNDLE.matches(it) } ?: error("Missing application bundle")
        val bundle = fetch(originUrl.resolve(path)?.toString() ?: error("Missing application bundle"))
        val endpoint = Regex("\\\"endpoint\\\":\\\"(${APPSYNC_ENDPOINT.pattern})\\\"").findAll(bundle).firstOrNull { match ->
            val after = bundle.substring(match.range.last + 1).substringBefore("\"endpoint\"")
            "\"shortName\":\"Prod\"" in after
        }?.groupValues?.get(1) ?: if (allowTestEndpoint) origin + "/graphql" else error("Missing production endpoint")
        return endpoint to key
    }

    private fun writeConfig(value: Pair<String, String>) {
        runCatching {
            cacheDir.mkdirs()
            val temp = File(cacheDir, configFile.name + ".tmp")
            temp.writeText(Json.encodeToString(PublicConfig(value.first, value.second, clock())))
            check(temp.renameTo(configFile))
        }
    }

    private fun invalidateConfig() {
        config = null
        runCatching { configFile.delete() }
    }

    private fun trusted(endpoint: String) = APPSYNC_ENDPOINT.matches(endpoint) || (allowTestEndpoint && endpoint == origin + "/graphql")
    private fun trustedKey(key: String) = key.length in 1..512 && key.all { it.code in 0x21..0x7E }

    private suspend fun graphql(query: String, variables: JsonObject): JsonObject {
        repeat(2) { attempt ->
            try {
                val (endpoint, key) = configuration()
                val root = SourceJson.parse(fetch(endpoint, buildJsonObject { put("query", query); put("variables", variables) }.toString(), key)).jsonObject
                check(root["errors"]?.jsonArray.isNullOrEmpty()) { "Goodreads could not return recommendations. Try again later." }
                return root["data"]?.jsonObject ?: error("Missing GraphQL data")
            } catch (e: ConfigExpired) { invalidateConfig(); if (attempt == 1) error("Goodreads access is temporarily unavailable. Try again later.") }
        }
        error("No response")
    }
    companion object {
        private const val TTL = 7L * 24 * 60 * 60 * 1000
        /** The public configuration is re-scraped daily; a GraphQL 401/403 invalidates it sooner. */
        private const val CONFIG_TTL = 24L * 60 * 60 * 1000
        private const val CHALLENGE_COOLDOWN = 10L * 60 * 1000
        private const val MAX_REDIRECTS = 3
        private const val USER_AGENT = "MyAudiobooks/GoodreadsMetadata"
        private const val CHALLENGE_MESSAGE = "Goodreads is temporarily blocking automated requests (HTTP 202). Try again later or open the book on Goodreads."
        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
        private val APP_BUNDLE = Regex("/_next/static/chunks/pages/_app-[a-zA-Z0-9]+\\.js")
        private val APPSYNC_ENDPOINT = Regex("https://[a-z0-9]+\\.appsync-api\\.[a-z]{2}-[a-z]+-[0-9]+\\.amazonaws\\.com/graphql")
        internal fun legacyId(book: CatalogBook): String? {
            if (book.sourceId == "goodreads" && book.id.matches(Regex("[1-9][0-9]{0,9}")) && book.id.toLong() <= Int.MAX_VALUE) return book.id
            val uri = runCatching { URI(book.goodreadsUrl ?: return null) }.getOrNull() ?: return null
            if (uri.scheme != "https" || uri.host !in setOf("www.goodreads.com", "goodreads.com") || uri.userInfo != null || uri.port != -1) return null
            return Regex("^/book/show/([1-9][0-9]{0,9})(?:[.-].*)?$").matchEntire(uri.path)?.groupValues?.get(1)?.takeIf { it.toLong() <= Int.MAX_VALUE }
        }
        /** Goodreads page for [book]: its exact book page when the legacy id is known, otherwise a title/author search. */
        internal fun openUrl(book: CatalogBook): String? {
            legacyId(book)?.let { return "https://www.goodreads.com/book/show/$it" }
            val query = "${detailSearchTitle(book)} ${book.author}".trim().take(200)
            if (query.isEmpty()) return null
            return "https://www.goodreads.com/search".toHttpUrl().newBuilder().addQueryParameter("q", query).build().toString()
        }
        internal fun parseSimilar(data: JsonObject): List<CatalogBook> {
            val edges = data["getSimilarBooks"]?.jsonObject?.get("edges")?.jsonArray ?: error("Missing recommendations")
            return edges.take(20).map { edge ->
                val node = edge.jsonObject["node"]!!.jsonObject
                fun text(name: String) = (node[name] as? JsonPrimitive)?.contentOrNull
                val id = text("legacyId")?.takeIf { it.matches(Regex("[1-9][0-9]{0,9}")) && it.toLong() <= Int.MAX_VALUE } ?: error("Missing book identity")
                val title = text("title")?.takeIf { it.isNotBlank() } ?: error("Missing book title")
                val author = node["primaryContributorEdge"]?.jsonObject?.get("node")?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull ?: error("Missing book author")
                val stats = (node["work"] as? JsonObject)?.get("stats") as? JsonObject
                CatalogBook("goodreads", id, title, author, coverUrl = text("imageUrl")?.takeIf { value ->
                    val uri = runCatching { URI(value) }.getOrNull()
                    uri?.scheme == "https" && uri.host in setOf("i.gr-assets.com", "images.gr-assets.com", "m.media-amazon.com") && uri.userInfo == null && uri.port == -1
                },
                    goodreadsUrl = "https://www.goodreads.com/book/show/$id",
                    goodreadsRating = (stats?.get("averageRating") as? JsonPrimitive)?.doubleOrNull?.takeIf { it in 0.0..5.0 },
                    goodreadsRatingCount = (stats?.get("ratingsCount") as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }).normalizedMetadata()
            }
        }
        private const val SIMILAR_QUERY = "query(\$id:ID!,\$pagination:PaginationInput){getSimilarBooks(id:\$id,pagination:\$pagination){edges{node{legacyId title imageUrl work{stats{averageRating ratingsCount}} primaryContributorEdge{node{name}}}}}}"
    }
}
