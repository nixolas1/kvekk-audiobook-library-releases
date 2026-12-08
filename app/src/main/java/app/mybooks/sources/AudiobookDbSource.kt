package app.mybooks.sources

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Built-in adapter for the public AudiobookDB API (`GET /api/books?q=`, anonymous, title search only).
 * Metadata only: AudiobookDB carries no audio, so results never have an audioUrl.
 * Data is used under AudiobookDB's personal/noncommercial terms; show attribution in the UI.
 */
class AudiobookDbSource(private val fetcher: HttpFetcher) : CatalogSource {
    override val info = SourceInfo(
        id = ID,
        name = "AudiobookDB",
        description = "Public audiobook catalog (audiobookdb.org). Title search; metadata only, no audio.",
        builtIn = true,
    )
    override val permissions = SourcePermissions(listOf(API_HOST, CDN_HOST), listOf("catalog.search"))

    private val hosts = setOf(API_HOST, CDN_HOST)

    override suspend fun search(query: String): List<CatalogBook> {
        val q = normalizeQuery(query)
        return searchWithVariants(q, ::fetch)
    }

    private suspend fun fetch(q: String): List<CatalogBook> {
        val url = "https://$API_HOST/api/books".toHttpUrl().newBuilder()
            .addQueryParameter("take", PAGE_SIZE.toString())
            .addQueryParameter("q", q)
            .build().toString()
        return parse(fetcher.get(url, hosts).requireOk())
    }

    companion object {
        const val ID = "audiobookdb"
        const val API_HOST = "audiobookdb.org"
        const val CDN_HOST = "cdn.audiobookdb.org"
        private const val PAGE_SIZE = 25

        /** Pure: AudiobookDB list JSON → books. Items without id or title are skipped. */
        fun parse(body: String): List<CatalogBook> {
            val root = try {
                app.mybooks.sources.SourceJson.parse(body)
            } catch (e: Exception) {
                throw SourceException.SourceChanged("response is not JSON", e)
            }
            if (root !is JsonArray) throw SourceException.SourceChanged("expected a JSON array of books")
            return root.mapNotNull { (it as? JsonObject)?.let(::mapBook) }
        }

        private fun mapBook(o: JsonObject): CatalogBook? {
            val id = o.str("id")?.takeIf { it.isNotBlank() } ?: return null
            val title = TextSanitizer.line(o.str("title"), TextSanitizer.MAX_TITLE).ifEmpty { return null }
            val authors = (o["authors"] as? JsonArray).orEmpty()
                .mapNotNull { TextSanitizer.line((it as? JsonObject)?.str("name"), 120).ifEmpty { null } }
                .distinct()
            val seriesObj = o["series"] as? JsonObject
            val seriesTitle = TextSanitizer.line((seriesObj?.get("series") as? JsonObject)?.str("title"), 200)
            val label = ((seriesObj?.get("position") as? JsonObject)?.str("label")
                ?: (seriesObj?.get("ordinal") as? JsonPrimitive)?.contentOrNull)
                ?.let { TextSanitizer.line(it, 20) }.orEmpty()
            val series = when {
                seriesTitle.isEmpty() -> null
                label.isEmpty() -> seriesTitle
                else -> "$seriesTitle #$label"
            }
            val cover = audiobookDbCoverUrl(UrlPolicy.allowedHttpsOrNull((o["image"] as? JsonObject)?.str("url"), setOf(CDN_HOST)))
            val tags = (labels(o["genres"]) + labels(o["tags"])).distinct()
            return CatalogBook(
                sourceId = ID,
                id = id,
                title = title,
                author = authors.joinToString(", ").take(TextSanitizer.MAX_AUTHOR),
                description = TextSanitizer.description(o.str("description")),
                coverUrl = cover,
                series = series,
                tags = tags,
            )
        }

        private fun labels(e: JsonElement?): List<String> = (e as? JsonArray).orEmpty()
            .mapNotNull { TextSanitizer.line((it as? JsonObject)?.str("title"), 60).ifEmpty { null } }
    }
}

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private val BARE_COVER_PATH = Regex("^/[0-9a-fA-F]{64}$")

/** AudiobookDB returns bare CDN paths (404); the CDN serves sized variants beneath them. */
fun audiobookDbCoverUrl(url: String?): String? {
    if (url.isNullOrBlank()) return url
    val parsed = url.toHttpUrlOrNull() ?: return url
    if (parsed.host != AudiobookDbSource.CDN_HOST || !BARE_COVER_PATH.matches(parsed.encodedPath) || parsed.query != null) return url
    return url.trimEnd('/') + "/medium.jpg"
}

/** Coil mapper so every image loader fixes AudiobookDB bare CDN covers; null means not handled. */
class AudiobookDbCoverMapper : coil.map.Mapper<String, String> {
    override fun map(data: String, options: coil.request.Options): String? = mapAudiobookDbCover(data)
}

internal fun mapAudiobookDbCover(data: String): String? = audiobookDbCoverUrl(data).takeIf { it != data }
