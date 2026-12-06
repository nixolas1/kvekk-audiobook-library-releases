package app.mybooks.sources.libro

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.AudioPreview
import app.mybooks.sources.BooksellerRecommendation
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Account recording identity is the ISBN, never a title/author approximation. */
internal object LibroParser {
    fun strings(value: Any?): List<String> = when (value) {
        is JSONArray -> (0 until value.length()).mapNotNull { value.optString(it).takeIf(String::isNotBlank) }
        is String -> listOf(value).filter(String::isNotBlank)
        else -> emptyList()
    }
    fun owned(row: JSONObject): CatalogBook = recording(row, owned = true)
    fun recording(row: JSONObject, owned: Boolean = false): CatalogBook {
        val isbn = row.opt("isbn")?.toString().orEmpty()
        require(Regex("[0-9]{13}").matches(isbn)) { "Libro.fm returned an unsupported recording identity." }
        val title = row.optString("title").trim()
        require(title.isNotBlank()) { "Libro.fm returned a recording without a title." }
        val info = row.optJSONObject("audiobook_info") ?: JSONObject()
        val series = row.optString("series").takeUnless { it.isBlank() || it == "null" }
        val position = row.opt("series_num")?.toString()?.takeUnless { it == "null" || it.isBlank() }
        val date = row.optString("publication_date").take(10).takeIf { Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(it) }
        val genres = row.optJSONArray("genres")
        return CatalogBook(LibroSource.ID, isbn, title, strings(row.opt("authors")).joinToString(", ").ifBlank { "Unknown author" },
            description = Jsoup.parse(row.optString("description")).text(),
            coverUrl = image(row.optString("cover_url")),
            series = series?.let { it + (position?.let { n -> " #$n" } ?: "") },
            narrator = strings(info.opt("narrators")).ifEmpty { strings(row.opt("narrators")) }.joinToString(", ").takeIf(String::isNotBlank),
            durationMs = info.optDouble("duration", 0.0).takeIf { it.isFinite() && it in 0.0..10_000_000.0 }?.let { (it * 1000).toLong() } ?: 0,
            sizeBytes = info.optLong("size_bytes", 0).coerceAtLeast(0), releaseDate = date,
            language = info.optString("audio_language").takeIf(String::isNotBlank),
            tags = if (genres == null) emptyList() else (0 until genres.length()).mapNotNull { genres.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank) },
            isbn = isbn, sourceUrl = LibroSource.productUrl(isbn), availabilityLabel = if (owned) "In your Libro.fm library" else "Check edition and availability on Libro.fm")
    }
    fun preview(raw: String, isbn: String): AudioPreview? {
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.host != "samples.libro.fm" || url.port != 443 ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null ||
            !Regex("/${Regex.escape(isbn)}_sample\\.(?:m4a|mp3)").matches(url.encodedPath)) return null
        return AudioPreview(LibroSource.ID, isbn, url.toString(), LibroSource.productUrl(isbn))
    }
    fun recommendations(row: JSONObject, isbn: String): List<BooksellerRecommendation> {
        val rows = row.optJSONArray("recommendations") ?: return emptyList()
        return (0 until minOf(rows.length(), 200)).mapNotNull { index ->
            val item = rows.optJSONObject(index) ?: return@mapNotNull null
            fun clean(key: String, limit: Int): String = (item.opt(key) as? String)?.let { Jsoup.parse(it).text().trim() }
                ?.takeIf { it.isNotBlank() && it.length <= limit }.orEmpty()
            val text = clean("review", 4000)
            val person = clean("reviewer", 200)
            val shop = clean("org", 200)
            if (text.isBlank() || person.isBlank() || shop.isBlank()) return@mapNotNull null
            BooksellerRecommendation(text, person, shop, LibroSource.productUrl(isbn), LibroSource.ID, isbn)
        }.distinctBy { Triple(it.text, it.person, it.bookshop) }.take(3)
    }
    fun image(raw: String): String? {
        val url = (if (raw.startsWith("//")) "https:$raw" else raw).toHttpUrlOrNull() ?: return null
        return url.takeIf { it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() &&
            (it.host == "libro.fm" || it.host.endsWith(".libro.fm")) }?.toString()
    }
}
