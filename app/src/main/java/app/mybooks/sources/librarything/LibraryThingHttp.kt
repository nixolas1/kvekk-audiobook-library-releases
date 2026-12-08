package app.mybooks.sources.librarything

import app.mybooks.sources.*
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Fixed HTTPS origins, no redirects, no logging interceptor and sanitized errors. */
class LibraryThingHttpTransport : LibraryThingTransport {
    private val client = OkHttpClient.Builder().retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).callTimeout(25, TimeUnit.SECONDS).build()
    override suspend fun request(key: String, isbns: List<String>): String = withContext(Dispatchers.IO) {
        val url = libraryThingRequestUrl(key, isbns)
        try { recommendationHttp(client, Request.Builder().url(url).header("User-Agent", "Kvekk/LibraryThingRecommendations").build(), 1_048_576) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { throw IllegalStateException("LibraryThing request failed.") }
    }
}

/** Bibliographic lookup is optional and source-gated by the caller; ISBNs never imply audiobook availability. */
class OpenLibraryIsbnResolver(private val directory: File) : LibraryThingBibliography {
    private val client = OkHttpClient.Builder().retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).callTimeout(15, TimeUnit.SECONDS).build()
    private suspend fun json(path: String): JsonObject = withContext(Dispatchers.IO) {
        val url = "https://openlibrary.org$path".toHttpUrl()
        val cache = File(directory, java.security.MessageDigest.getInstance("SHA-256").digest(path.toByteArray()).joinToString("") { "%02x".format(it) } + ".json")
        if (cache.exists() && System.currentTimeMillis() - cache.lastModified() in 0 until 30L * 24 * 60 * 60_000) return@withContext app.mybooks.sources.SourceJson.parse(cache.readText()).jsonObject
        try {
            val body = recommendationHttp(client, Request.Builder().url(url).header("User-Agent", "Kvekk/OptionalIsbnLookup").build(), 2_097_152)
            val parsed = app.mybooks.sources.SourceJson.parse(body).jsonObject
            directory.mkdirs(); cache.writeText(body)
            directory.listFiles()?.sortedByDescending { it.lastModified() }?.drop(180)?.forEach { it.delete() }
            parsed
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) {
            if (cache.exists()) app.mybooks.sources.SourceJson.parse(cache.readText()).jsonObject else error("Bibliographic lookup unavailable")
        }
    }
    override suspend fun isbnFor(book: CatalogBook): String? = try {
        val query = "https://openlibrary.org/search.json".toHttpUrl().newBuilder().addQueryParameter("title", detailSearchTitle(book))
            .addQueryParameter("author", book.author).addQueryParameter("fields", "key,title,author_name,isbn").addQueryParameter("limit", "5").build()
        val results = json(query.encodedPath + "?" + query.encodedQuery)["docs"]?.jsonArray.orEmpty().mapNotNull { item ->
            val doc = item.jsonObject
            val title = doc["title"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val author = doc["author_name"]?.jsonArray?.map { it.jsonPrimitive.content }?.joinToString(", ") ?: return@mapNotNull null
            val candidate = CatalogBook("org.openlibrary.metadata", doc["key"]?.jsonPrimitive?.content.orEmpty(), title, author).normalizedMetadata()
            if (!sameDetailWork(book, candidate)) return@mapNotNull null
            doc["isbn"]?.jsonArray.orEmpty().firstNotNullOfOrNull { it.jsonPrimitive.contentOrNull?.let(::canonicalIsbn) }
        }.distinct()
        results.singleOrNull()
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (_: Exception) { null }
    override suspend fun bookFor(isbn: String): CatalogBook? = canonicalIsbn(isbn)?.let { booksFor(listOf(it))[it] }
    override suspend fun booksFor(isbns: List<String>): Map<String, CatalogBook> {
        val wanted = isbns.mapNotNull(::canonicalIsbn).distinct().take(32)
        val results = linkedMapOf<String, CatalogBook>()
        val unresolved = wanted.filter { isbn ->
            val file = File(directory, "edition-$isbn.json")
            val cached = runCatching { Json.decodeFromString<CatalogBook>(file.readText()) }.getOrNull()?.takeIf { it.isbn == isbn }
            if (cached != null) results[isbn] = cached
            cached == null || System.currentTimeMillis() - file.lastModified() !in 0 until 30L * 24 * 60 * 60_000
        }
        unresolved.chunked(16).forEach { chunk ->
            val response = try { json("/api/books?bibkeys=" + chunk.joinToString(",") { "ISBN:$it" } + "&format=json&jscmd=data") }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { null }
            if (response != null) parseOpenLibraryEditions(response, chunk).forEach { (isbn, book) ->
                results[isbn] = book
                directory.mkdirs(); File(directory, "edition-$isbn.json").writeText(kotlinx.serialization.json.Json.encodeToString(CatalogBook.serializer(), book))
            }
        }
        return results
    }

}

internal fun libraryThingRequestUrl(key: String, isbns: List<String>) =
    "https://www.librarything.com/api/multirecommendations.php".toHttpUrl().newBuilder()
        .addQueryParameter("apiKey", key).addQueryParameter("isbns", isbns.joinToString(","))
        .addQueryParameter("maxItems", "16").addQueryParameter("maxPerAuthor", "2").build()

/** Validate every returned edition independently; a neighboring ISBN cannot fill missing identity. */
internal fun parseOpenLibraryEditions(response: JsonObject, wanted: List<String>): Map<String, CatalogBook> = wanted.mapNotNull { valid ->
    val edition = response["ISBN:$valid"]?.jsonObject ?: return@mapNotNull null
    val actualIsbns = edition["identifiers"]?.jsonObject?.let { ids -> ids["isbn_10"]?.jsonArray.orEmpty() + ids["isbn_13"]?.jsonArray.orEmpty() }
        .orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull?.let(::canonicalIsbn) }
    if (valid !in actualIsbns) return@mapNotNull null
    val title = edition["title"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank) ?: return@mapNotNull null
    val names = edition["authors"]?.jsonArray.orEmpty().mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank) }
    if (names.isEmpty()) return@mapNotNull null
    val tags = edition["subjects"]?.jsonArray.orEmpty().mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull }.take(10)
    valid to CatalogBook("org.openlibrary.metadata", valid, title, names.joinToString(", "), tags = tags,
        coverUrl = "https://covers.openlibrary.org/b/isbn/$valid-M.jpg?default=false", isbn = valid).normalizedMetadata()
}.toMap()

private suspend fun recommendationHttp(client: OkHttpClient, request: Request, maximum: Long): String =
    kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                if (continuation.isActive) continuation.resumeWith(Result.failure(IllegalStateException("Recommendation service unavailable.")))
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                val value = runCatching { response.use {
                    check(it.code == 200) { "Recommendation service unavailable." }
                    val source = it.body?.source() ?: error("Empty response")
                    source.request(maximum + 1); check(source.buffer.size <= maximum) { "Response too large" }; source.buffer.readUtf8()
                } }
                if (continuation.isActive) continuation.resumeWith(value.fold({ Result.success(it) }, { Result.failure(IllegalStateException("Recommendation service unavailable.")) }))
            }
        })
    }
