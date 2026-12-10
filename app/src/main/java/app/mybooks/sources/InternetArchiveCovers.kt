package app.mybooks.sources

import app.mybooks.sources.librarything.canonicalIsbn
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Public book metadata and item thumbnails. No account, file paths or acquisition IDs are sent. */
internal class InternetArchiveCovers(private val fetcher: HttpFetcher) {
    suspend fun search(seed: CatalogBook): List<CoverCandidate> {
        val title = detailSearchTitle(seed).words().joinToString(" ")
        if (title.isEmpty()) return emptyList()
        val author = coverSearchAuthor(seed)?.words().orEmpty()
        val terms = buildString {
            append("title:\"$title\"")
            if (author.isNotEmpty()) append(" AND creator:(${author.joinToString(" AND ")})")
        }
        val isbn = seed.isbn?.let(::canonicalIsbn)
        val query = if (isbn == null) terms else "(($terms) OR isbn:\"$isbn\")"
        val url = "https://archive.org/advancedsearch.php".toHttpUrl().newBuilder()
            .addQueryParameter("q", "mediatype:texts AND $query")
            .addQueryParameter("fl[]", "title").addQueryParameter("fl[]", "creator")
            .addQueryParameter("fl[]", "identifier").addQueryParameter("fl[]", "isbn")
            .addQueryParameter("rows", "24").addQueryParameter("output", "json").build()
        val response = SourceJson.parse(fetcher.get(url.toString(), setOf("archive.org")).requireOk()).jsonObject
        val docs = response.getValue("response").jsonObject.getValue("docs").jsonArray
        return docs.mapNotNull { entry ->
            val item = entry as? JsonObject ?: return@mapNotNull null
            val id = item.valuesFor("identifier").firstOrNull()?.takeIf { identifier.matches(it) } ?: return@mapNotNull null
            val bookTitle = item.valuesFor("title").firstOrNull() ?: return@mapNotNull null
            val authors = item.valuesFor("creator").map(::archiveAuthor)
            val matchesIsbn = isbn?.takeIf { wanted -> item.valuesFor("isbn").any { canonicalIsbn(it) == wanted } }
            val book = CatalogBook("archive.org", id, bookTitle, authors.joinToString(", "),
                coverUrl = "https://archive.org/services/img/$id", sourceUrl = "https://archive.org/details/$id", isbn = matchesIsbn)
            coverCandidate(seed, book, "Internet Archive", thumbnail = true)
        }
    }

    private fun JsonObject.valuesFor(name: String): List<String> = when (val field = get(name)) {
        is JsonArray -> field.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        is JsonPrimitive -> listOfNotNull(field.contentOrNull)
        else -> emptyList()
    }

    // Archive records often use library-authority names, e.g. "Austen, Jane, 1775-1817".
    private fun archiveAuthor(value: String): String {
        val parts = value.split(',').map(String::trim)
        return if (parts.size > 1 && parts[1].firstOrNull()?.isLetter() == true) "${parts[1]} ${parts[0]}" else parts.first()
    }

    private fun String.words() = tokens.findAll(this).map { it.value }.take(32).toList()

    companion object {
        private val tokens = Regex("""[\p{L}\p{N}]+""")
        private val identifier = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,199}")
    }
}
