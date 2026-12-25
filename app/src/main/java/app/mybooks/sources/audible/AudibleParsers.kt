package app.mybooks.sources.audible

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.AudioPreview
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import app.mybooks.sources.SourceException
import app.mybooks.sources.TextSanitizer
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class ProductPage(val books: List<CatalogBook>, val rawCount: Int, val totalResults: Int?)

internal object AudibleParsers {
    val ASIN = Regex("^[A-Z0-9]{10}$")

    /** Parses `{"products":[...]}` (catalog) or `{"items":[...]}` (library). Skips entries without a valid ASIN/title. */
    fun products(body: String, sourceId: String, marketDomain: String = "com"): ProductPage {
        val root = try { JSONObject(body) } catch (e: JSONException) {
            throw SourceException.SourceChanged("not JSON", e)
        }
        val arr: JSONArray = root.optJSONArray("items") ?: root.optJSONArray("products")
            ?: throw SourceException.SourceChanged("missing item list")
        val books = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { o -> book(o, sourceId, marketDomain) } }
        return ProductPage(books, arr.length(), if (root.has("total_results")) root.optInt("total_results") else null)
    }

    private fun book(o: JSONObject, sourceId: String, marketDomain: String): CatalogBook? {
        val asin = o.optString("asin")
        val mainTitle = audibleDisplayTitle(TextSanitizer.line(o.optString("title"), TextSanitizer.MAX_TITLE))
        val subtitle = TextSanitizer.line(if (o.isNull("subtitle")) "" else o.optString("subtitle").takeUnless { it == "null" }.orEmpty(), TextSanitizer.MAX_TITLE)
        val title = if (subtitle.isNotEmpty() && !mainTitle.contains(subtitle, ignoreCase = true))
            TextSanitizer.line("$mainTitle: $subtitle", TextSanitizer.MAX_TITLE) else mainTitle
        if (!ASIN.matches(asin) || mainTitle.isEmpty()) return null
        val authors = names(o.optJSONArray("authors"))
        val series = o.optJSONArray("series")?.optJSONObject(0)?.let { s ->
            val name = TextSanitizer.line(s.optString("title"), 200)
            val seq = TextSanitizer.line(s.optString("sequence"), 20)
            if (name.isEmpty()) null else if (seq.isEmpty()) name else "$name #$seq"
        }
        val images = o.optJSONObject("product_images")
        val cover = images?.let { img ->
            (img.optString("500").ifEmpty { img.keys().asSequence().map { img.optString(it) }.firstOrNull { it.isNotEmpty() } ?: "" })
                .takeIf { it.startsWith("https://") }
        }
        val desc = o.optString("publisher_summary").ifEmpty { o.optString("merchandising_summary") }
        val overall = o.optJSONObject("rating")?.optJSONObject("overall_distribution")
        val rating = overall?.optDouble("average_rating", Double.NaN)?.takeIf { it.isFinite() && it > 0.0 && it <= 5.0 }
        val ratingCount = overall?.optInt("num_ratings", -1)?.takeIf { it > 0 }
        return CatalogBook(
            sourceId = sourceId,
            id = asin,
            title = title,
            author = TextSanitizer.line(authors.joinToString(", "), TextSanitizer.MAX_AUTHOR),
            description = TextSanitizer.description(desc),
            coverUrl = cover,
            series = series,
            sourceUrl = "https://www.audible.$marketDomain/pd/$asin",
            language = TextSanitizer.line(o.optString("language"), 80).takeIf { it.isNotEmpty() },
            audibleRating = rating?.takeIf { ratingCount != null },
            audibleRatingCount = ratingCount?.takeIf { rating != null },
            audibleUrl = if (rating != null && ratingCount != null) "https://www.audible.$marketDomain/pd/$asin" else null,
            durationMs = o.optLong("runtime_length_min", 0).coerceAtLeast(0) * 60_000L,
            releaseDate = isoDate(o.optString("release_date")),
            priceLabel = cashPrice(o.optJSONObject("price")),
            preview = preview(o.optString("sample_url"), sourceId, asin, marketDomain),
            narrator = names(o.optJSONArray("narrators")).joinToString(", ").takeIf { it.isNotEmpty() }
                ?.let { TextSanitizer.line(it, TextSanitizer.MAX_AUTHOR) }?.takeIf { it.isNotEmpty() },
            purchasedAt = purchaseInstant(o.optString("purchase_date")),
        )
    }

    private val offsetWithoutColon = Regex("([+-]\\d{2})(\\d{2})$")

    /** Library `purchase_date` is an ISO-8601 instant (`2024-03-09T14:36:31.318+00:00`, `Z` or `+0000`) or a bare
     * `yyyy-MM-dd` (midnight UTC, day precision only); anything missing or malformed is unknown. */
    internal fun purchaseInstant(raw: String?): Long? {
        val text = raw?.trim().orEmpty()
        if ('T' !in text) return runCatching { java.time.LocalDate.parse(text) }.getOrNull()
            ?.atStartOfDay(java.time.ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
        return runCatching { java.time.OffsetDateTime.parse(text.replace(offsetWithoutColon, "$1:$2")).toInstant().toEpochMilli() }.getOrNull()
    }

    /** Public catalog list prices are retail cash amounts, independent of account membership. */
    private fun cashPrice(price: JSONObject?): String? {
        val retail = price?.optJSONObject("list_price") ?: return null
        if (retail.optString("type") != "list") return null
        val cash = app.mybooks.sources.purchase.StorefrontPrice.amount(retail.opt("base")?.toString(), retail.optString("currency_code")) ?: return null
        val credits = price.opt("credit_price")?.toString()?.takeIf { it.matches(Regex("[0-9]{1,3}(?:\\.0+)?")) }
            ?.toDoubleOrNull()?.toInt()?.takeIf { it in 1..100 }
        return "$cash retail" + (credits?.let { " · $it ${if (it == 1) "credit" else "credits"}" } ?: "")
    }

    private fun preview(raw: String, sourceId: String, asin: String, market: String): AudioPreview? {
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.host != "samples.audible.com" || url.port != 443 || url.username.isNotEmpty() ||
            url.password.isNotEmpty() || url.query != null || url.fragment != null ||
            !url.encodedPath.endsWith("_sample.mp3")) return null
        return AudioPreview(sourceId, asin, url.toString(), "https://www.audible.$market/pd/$asin")
    }

    private val ISO_DATE = Regex("^\\d{4}-\\d{2}-\\d{2}")

    /** Audible dates are `yyyy-MM-dd` (sometimes with a time suffix); anything else is unknown. */
    private fun isoDate(raw: String): String? = ISO_DATE.find(raw)?.value?.takeIf { runCatching { java.time.LocalDate.parse(it) }.isSuccess }

    private fun names(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank) }
}
