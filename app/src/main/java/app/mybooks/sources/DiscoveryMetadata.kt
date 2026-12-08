package app.mybooks.sources

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Public metadata discovery. Never supplies recording facts or an acquisition plan. */
class DiscoveryMetadata(private val fetcher: HttpFetcher) {
    private val hosts = setOf(AudiobookDbSource.API_HOST)
    private suspend fun get(path: String, vararg params: Pair<String, String>): JsonElement {
        val url = "https://audiobookdb.org/api/$path".toHttpUrl().newBuilder()
        params.forEach { (k, v) -> url.addQueryParameter(k, v) }
        return app.mybooks.sources.SourceJson.parse(fetcher.get(url.build().toString(), hosts).requireOk())
    }

    suspend fun books(kind: String, name: String): List<CatalogBook> {
        if (kind !in setOf("author", "series")) return emptyList()
        val route = if (kind == "series") "series" else "people"
        val variants = listOf(name, SearchRanking.withoutLeadingArticle(SearchRanking.normalize(name))).distinctBy { it.lowercase() }
        val matches = variants.flatMap { query ->
            (get(route, "q" to query, "take" to "10") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        }.distinctBy { it.str("id") }.filter {
            discoveryName(it.str(if (kind == "series") "title" else "name").orEmpty()) == discoveryName(name)
        }
        // A label alone cannot disambiguate two entities. Existing source search remains available.
        if (matches.size != 1) return emptyList()
        val id = matches.single().str("id")?.takeIf { it.matches(Regex("[A-Za-z0-9]{12}")) } ?: return emptyList()
        val detail = get("$route/$id", "include" to if (kind == "series") "books" else "roles,series").jsonObject
        val ids = if (kind == "series") detail.array("books").mapNotNull { it.obj("book")?.str("id") }
        else detail.array("roles").filter { it.obj("role")?.str("name").equals("Author", true) }.mapNotNull { it.obj("book")?.str("id") }
        val result = mutableListOf<CatalogBook>()
        // Bounded, sequential requests respect the public service's budget. Cache at the repository boundary.
        for (bookId in ids.distinct().take(24)) {
            if (!bookId.matches(Regex("[A-Za-z0-9]{12}"))) continue
            try {
                parseBook(get("books/$bookId", "include" to "people,series,images,genres,tags").jsonObject, if (kind == "series") name else null)?.let(result::add)
            } catch (e: CancellationException) { throw e }
        }
        return result
    }

    companion object {
        internal fun parseBook(o: JsonObject, preferredSeries: String? = null): CatalogBook? {
            val id = o.str("id") ?: return null
            val title = TextSanitizer.line(o.str("title"), TextSanitizer.MAX_TITLE).ifBlank { return null }
            val authors = o.array("people").filter { it.obj("role")?.str("name").equals("Author", true) }
                .mapNotNull { it.obj("person")?.str("name") }.distinct()
            val memberships = o.array("series")
            val membership = memberships.firstOrNull { discoveryName(it.obj("series")?.str("title").orEmpty()) == discoveryName(preferredSeries.orEmpty()) }
                ?: memberships.firstOrNull()
            val series = membership?.obj("series")?.str("title")
            val position = membership?.obj("position")?.str("label")
                ?: (membership?.get("ordinal") as? JsonPrimitive)?.contentOrNull
            val image = o.obj("coverImage") ?: o.array("images").firstOrNull()
            return CatalogBook(AudiobookDbSource.ID, id, title, TextSanitizer.line(authors.joinToString(", "), TextSanitizer.MAX_AUTHOR),
                description = TextSanitizer.description(o.str("description")),
                coverUrl = audiobookDbCoverUrl(UrlPolicy.allowedHttpsOrNull(image?.str("url"), setOf(AudiobookDbSource.CDN_HOST))),
                series = series?.let { if (position.isNullOrBlank()) it else "$it #$position" },
                tags = (o.array("tags") + o.array("genres")).mapNotNull { it.str("title") }.distinct())
        }
    }
}

private fun JsonObject.array(key: String) = (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
private fun JsonObject.obj(key: String) = this[key] as? JsonObject
