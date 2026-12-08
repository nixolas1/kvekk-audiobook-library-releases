package app.mybooks.sources.goodreads

import app.mybooks.sources.normalizedMetadata
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.catalogWorkKey
import app.mybooks.sources.sameDetailWork
import app.mybooks.sources.detailSearchTitle
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.jsoup.Jsoup
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

@Serializable
data class GoodreadsRelatedResult(val books: List<CatalogBook>, val checkedAt: Long = 0, val stale: Boolean = false, val warning: String? = null)

/** Native, metadata-only Goodreads adapter. Public site configuration stays in memory only. */
class GoodreadsRelated(
    private val cacheDir: File,
    private val search: suspend (String) -> List<CatalogBook>,
    private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).followRedirects(false).build(),
    private val origin: String = "https://www.goodreads.com",
    private val clock: () -> Long = System::currentTimeMillis,
    private val allowTestEndpoint: Boolean = false,
) {
    private val lock = Mutex()
    private var config: Pair<String, String>? = null
    private var retryAt = 0L
    private val generation = AtomicLong(0)
    private var lastKey: String? = null
    private var lastResult: GoodreadsRelatedResult? = null

    suspend fun load(seed: CatalogBook, force: Boolean = false): GoodreadsRelatedResult = withContext(Dispatchers.IO) {
        val requestedGeneration = generation.get()
        lock.withLock {
            val key = catalogWorkKey(seed) + "|" + (legacyId(seed) ?: "")
            // Concurrent refreshes share the response produced after they started waiting.
            if (lastKey == key && lastResult != null && generation.get() > requestedGeneration) return@withLock lastResult!!
            val file = File(cacheDir, MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) } + ".json")
            val cached = runCatching {
                val saved = Json.decodeFromString<GoodreadsRelatedResult>(file.readText())
                saved.copy(books = saved.books.map { it.normalizedMetadata() })
            }.getOrNull()
            if (!force && cached != null && clock() - cached.checkedAt in 0 until TTL) return@withLock cached
            try {
                check(clock() >= retryAt) { "Goodreads is rate limited. Try again later." }
                val id = legacyId(seed) ?: match(seed)
                val book = graphql("query(\$id:Int!){getBookByLegacyId(legacyId:\$id){id}}", buildJsonObject { put("id", id.toInt()) })["getBookByLegacyId"]?.jsonObject
                val kca = book?.get("id")?.jsonPrimitive?.contentOrNull ?: error("This book could not be found on Goodreads.")
                val data = graphql(SIMILAR_QUERY, buildJsonObject { put("id", kca); put("pagination", buildJsonObject { put("limit", 20) }) })
                val books = parseSimilar(data)
                val result = GoodreadsRelatedResult(books, clock())
                runCatching { cacheDir.mkdirs(); val temp = File(cacheDir, file.name + ".tmp"); temp.writeText(Json.encodeToString(result)); check(temp.renameTo(file)) }
                lastKey = key; lastResult = result; generation.incrementAndGet()
                result
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                (cached ?: GoodreadsRelatedResult(emptyList())).copy(stale = cached != null,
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

    private suspend fun fetch(url: String, body: String? = null, apiKey: String? = null): String {
        val request = Request.Builder().url(url).header("User-Agent", "MyAudiobooks/GoodreadsMetadata")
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
                        if (response.code == 429) {
                            retryAt = clock() + (response.header("Retry-After")?.toLongOrNull()?.coerceIn(60, 86400) ?: 300) * 1000
                            error("Goodreads is rate limited. Try again later.")
                        }
                        if (response.code == 401 || response.code == 403) throw ConfigExpired()
                        check(response.code == 200) { "Goodreads is unavailable (HTTP ${response.code}). Try again later." }
                        val source = response.body?.source() ?: error("Empty response")
                        source.request(4L * 1024 * 1024 + 1)
                        check(source.buffer.size <= 4L * 1024 * 1024) { "Response too large" }
                        val bytes = source.buffer.readByteArray()
                        check(bytes.size <= 4 * 1024 * 1024) { "Response too large" }
                        bytes.toString(Charsets.UTF_8)
                    } }
                    if (continuation.isActive) result.fold(continuation::resume, continuation::resumeWithException)
                }
            })
        }
    }

    private class ConfigExpired : Exception()
    private suspend fun configuration(): Pair<String, String> {
        config?.let { return it }
        val doc = Jsoup.parse(fetch("$origin/giveaway"))
        val root = app.mybooks.sources.SourceJson.parse(doc.selectFirst("script#__NEXT_DATA__")?.data() ?: error("Missing public configuration")).jsonObject
        val key = root["props"]?.jsonObject?.get("pageProps")?.jsonObject?.get("apiKey")?.jsonPrimitive?.contentOrNull ?: error("Missing public configuration")
        val path = doc.select("script[src]").map { it.attr("src") }.firstOrNull { Regex("/_next/static/chunks/pages/_app-[a-zA-Z0-9]+\\.js").matches(it) } ?: error("Missing application bundle")
        val bundle = fetch(origin + path)
        val endpoint = Regex("\\\"endpoint\\\":\\\"(https://[a-z0-9]+\\.appsync-api\\.[a-z]{2}-[a-z]+-[0-9]+\\.amazonaws\\.com/graphql)\\\"").findAll(bundle).firstOrNull { match ->
            val after = bundle.substring(match.range.last + 1).substringBefore("\"endpoint\"")
            "\"shortName\":\"Prod\"" in after
        }?.groupValues?.get(1) ?: if (allowTestEndpoint) origin + "/graphql" else error("Missing production endpoint")
        return (endpoint to key).also { config = it }
    }
    private suspend fun graphql(query: String, variables: JsonObject): JsonObject {
        repeat(2) { attempt ->
            try {
                val (endpoint, key) = configuration()
                val root = app.mybooks.sources.SourceJson.parse(fetch(endpoint, buildJsonObject { put("query", query); put("variables", variables) }.toString(), key)).jsonObject
                check(root["errors"]?.jsonArray.isNullOrEmpty()) { "Goodreads could not return recommendations. Try again later." }
                return root["data"]?.jsonObject ?: error("Missing GraphQL data")
            } catch (e: ConfigExpired) { config = null; if (attempt == 1) error("Goodreads access is temporarily unavailable. Try again later.") }
        }
        error("No response")
    }
    companion object {
        private const val TTL = 7L * 24 * 60 * 60 * 1000
        internal fun legacyId(book: CatalogBook): String? {
            if (book.sourceId == "goodreads" && book.id.matches(Regex("[1-9][0-9]{0,9}")) && book.id.toLong() <= Int.MAX_VALUE) return book.id
            val uri = runCatching { URI(book.goodreadsUrl ?: return null) }.getOrNull() ?: return null
            if (uri.scheme != "https" || uri.host !in setOf("www.goodreads.com", "goodreads.com") || uri.userInfo != null || uri.port != -1) return null
            return Regex("^/book/show/([1-9][0-9]{0,9})(?:[.-].*)?$").matchEntire(uri.path)?.groupValues?.get(1)?.takeIf { it.toLong() <= Int.MAX_VALUE }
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
