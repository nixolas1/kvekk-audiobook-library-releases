package app.mybooks.sources.plugins

import app.mybooks.sources.AcquisitionPlanner
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.JsonPath
import app.mybooks.sources.SourceException
import app.mybooks.sources.TextSanitizer
import app.mybooks.sources.UrlPolicy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * `fields` / `vars` / `templates` of a record block (`search` or `details`).
 *
 * - `fields`: catalog field -> path or array of fallback paths (see [FIELD_NAMES]).
 * - `vars`: extra named values read from the record, usable only as `{name}` in `templates`.
 * - `templates`: `cover`, `audioUrl`, and/or `goodreadsUrl` built from [UrlTemplate]; used when the mapped field is
 *   absent or rejected. `{id}` is always available and is the book id.
 * - `extract`: optional [FieldExtraction] entries for `author`, `narrator`, `series`, `tags`,
 *   `priceLabel`, `availabilityLabel`. A target is mapped by `fields` or `extract`, never both.
 */
internal class RecordMapping private constructor(
    private val fields: Map<String, List<JsonPath>>,
    private val vars: Map<String, List<JsonPath>>,
    private val templates: Map<String, UrlTemplate>,
    private val extract: Map<String, FieldExtraction> = emptyMap(),
) {
    fun hasField(name: String) = name in fields || name in extract

    private fun JsonObject.first(paths: List<JsonPath>?) = paths?.firstNotNullOfOrNull { it.strings(this).firstOrNull() }

    /** The record's own id, or null when absent/unsafe. */
    fun idOf(o: JsonObject): String? = (o.first(fields["id"]) ?: extract["id"]?.apply(o)?.firstOrNull())?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_ID }

    /** Maps [o] to a book with the given [id]; `title` may be empty (details blocks need not map it). */
    fun book(o: JsonObject, id: String, sourceId: String, hosts: Set<String>, audioKind: String): CatalogBook {
        fun first(name: String) = o.first(fields[name])
        fun all(name: String) = extract[name]?.apply(o) ?: fields[name]?.firstNotNullOfOrNull { p -> p.strings(o).takeIf { it.isNotEmpty() } }.orEmpty()
        fun one(name: String, max: Int) = (extract[name]?.apply(o)?.joinToString(", ") ?: first(name))
            ?.let { TextSanitizer.line(it, max) }?.ifEmpty { null }
        fun templated(name: String): String? = templates[name]?.expand(hosts) { v -> if (v == "id") id else o.first(vars[v]) }

        val audio = AcquisitionPlanner.validateReference(first("audioUrl"), audioKind, hosts)
            ?: AcquisitionPlanner.validateReference(templated("audioUrl"), audioKind, hosts)
        val durationMs = Values.nonNegative(first("durationMs"), MAX_DURATION_MS)
            .takeIf { it > 0 } ?: Values.clockSeconds(first("durationSeconds"))?.let { Values.nonNegative((it * 1000).toString(), MAX_DURATION_MS) } ?: 0L
        return CatalogBook(
            sourceId = sourceId,
            id = id,
            title = TextSanitizer.line(first("title"), TextSanitizer.MAX_TITLE),
            author = all("author").map { TextSanitizer.line(it, 120) }.filter { it.isNotEmpty() }.distinct()
                .joinToString(", ").take(TextSanitizer.MAX_AUTHOR),
            description = TextSanitizer.description(first("description")),
            coverUrl = UrlPolicy.allowedHttpsOrNull(first("cover"), hosts) ?: UrlPolicy.allowedHttpsOrNull(templated("cover"), hosts),
            series = one("series", 200),
            audioUrl = audio?.first,
            audioKind = audio?.second,
            tags = all("tags").map { TextSanitizer.line(it, 60) }.filter { it.isNotEmpty() }.distinct().take(20),
            durationMs = durationMs,
            sizeBytes = Values.nonNegative(first("sizeBytes"), MAX_SIZE_BYTES),
            releaseDate = Values.isoDate(first("releaseDate")),
            sourceUrl = UrlPolicy.allowedHttpsOrNull(first("sourceUrl"), hosts)
                ?: UrlPolicy.allowedHttpsOrNull(templated("sourceUrl"), hosts),
            language = one("language", 80),
            uploadDate = Values.isoDate(first("uploadDate")),
            seeders = Values.seeders(first("seeders")),
            narrator = one("narrator", 120),
            availabilityLabel = one("availabilityLabel", 80),
            priceLabel = one("priceLabel", 40),
            goodreadsRating = Values.rating(first("goodreadsRating")),
            goodreadsRatingCount = Values.ratingCount(first("goodreadsRatingCount")),
            goodreadsUrl = UrlPolicy.allowedHttpsOrNull(first("goodreadsUrl"), hosts)
                ?: UrlPolicy.allowedHttpsOrNull(templated("goodreadsUrl"), hosts),
        )
    }

    companion object {
        const val MAX_ID = 200
        private const val MAX_DURATION_MS = 1000L * 3600 * 1000
        private const val MAX_SIZE_BYTES = 1L shl 40
        val FIELD_NAMES = setOf(
            "id", "title", "author", "description", "cover", "series", "audioUrl", "tags",
            "durationMs", "durationSeconds", "sizeBytes", "releaseDate", "narrator",
            "goodreadsRating", "goodreadsRatingCount", "goodreadsUrl", "sourceUrl", "language", "uploadDate", "seeders",
        )
        val TEMPLATE_FIELDS = setOf("cover", "audioUrl", "goodreadsUrl", "sourceUrl")
        const val MAX_PATHS = 4
        const val MAX_VARS = 8

        /**
         * Reads `fields`, `vars`, `templates` from [block] (named [what], e.g. "search"). Strict about
         * unknown names; throws [SourceException.InvalidPackage] with the first problem.
         * [requireIdAndTitle] is true for search; details are merged onto a known book.
         */
        fun parse(block: JsonObject, what: String, hosts: Set<String>, requireIdAndTitle: Boolean): RecordMapping {
            fun bad(why: String): Nothing = throw SourceException.InvalidPackage(why)
            val rawFields = block["fields"] as? JsonObject ?: bad("$what.fields must be an object")
            rawFields.keys.firstOrNull { it !in FIELD_NAMES }?.let { bad("unknown field '$it'; allowed: ${FIELD_NAMES.sorted().joinToString()}") }
            val fields = pathMap(rawFields, "$what.fields")
            val extractKeys = (block["extract"] as? JsonObject)?.keys.orEmpty()
            if (requireIdAndTitle && (("id" !in fields && "id" !in extractKeys) || "title" !in fields)) bad("$what.fields must map at least id and title")

            val rawVars = block["vars"] as? JsonObject
            if (block["vars"] != null && rawVars == null) bad("$what.vars must be an object")
            if (rawVars != null && rawVars.size > MAX_VARS) bad("$what.vars has more than $MAX_VARS entries")
            rawVars?.keys?.firstOrNull { !Regex("^[A-Za-z][A-Za-z0-9_]{0,31}$").matches(it) || it == "id" }
                ?.let { bad("$what.vars name '$it' is invalid (letters, digits, _; 'id' is reserved)") }
            val vars = rawVars?.let { pathMap(it, "$what.vars") }.orEmpty()

            val rawTemplates = block["templates"] as? JsonObject
            if (block["templates"] != null && rawTemplates == null) bad("$what.templates must be an object")
            val allowedVars = vars.keys + "id"
            val templates = rawTemplates?.mapValues { (k, v) ->
                if (k !in TEMPLATE_FIELDS) bad("$what.templates.$k is not allowed; templates can build: ${TEMPLATE_FIELDS.sorted().joinToString()}")
                val text = (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad("$what.templates.$k must be a string")
                UrlTemplate.parse(text, hosts, allowedVars, "$what.templates.$k")
            }.orEmpty()
            val extract = FieldExtraction.parseAll(block["extract"], what)
            extract.keys.firstOrNull { it in fields }?.let { bad("$what: '$it' is mapped in both fields and extract; use one") }
            return RecordMapping(fields, vars, templates, extract)
        }

        /** name -> path string or 1..[MAX_PATHS] fallback path strings, parsed. */
        fun pathMap(obj: JsonObject, what: String): Map<String, List<JsonPath>> = obj.mapValues { (k, v) ->
            val paths = when (v) {
                is JsonPrimitive -> if (v.isString) listOf(v.content) else null
                is JsonArray -> v.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: throw SourceException.InvalidPackage("$what.$k entries must be strings") }
                else -> null
            } ?: throw SourceException.InvalidPackage("$what.$k must be a path string or an array of paths")
            if (paths.isEmpty() || paths.size > MAX_PATHS) throw SourceException.InvalidPackage("$what.$k needs 1..$MAX_PATHS paths")
            paths.map { JsonPath.parse(it, "$what.$k") }
        }
    }
}

/** Pure value parsers for untrusted response strings. */
internal object Values {
    fun seeders(raw: String?): Int? = raw?.trim()?.takeIf { Regex("^[0-9]+$").matches(it) }?.toIntOrNull()

    fun rating(raw: String?): Double? = raw?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 && it <= 5.0 }

    fun ratingCount(raw: String?): Int? = raw?.trim()?.toIntOrNull()?.takeIf { it > 0 }

    /** Integer part of a non-negative finite number, or 0 when absent, invalid or above [max]. */
    fun nonNegative(raw: String?, max: Long): Long {
        val d = raw?.trim()?.toDoubleOrNull() ?: return 0
        if (!d.isFinite() || d < 0 || d > max) return 0
        return d.toLong()
    }

    /** `90`, `90.5`, `1:30`, `1:02:03`, `16:31.09` -> seconds; null if not a duration. */
    fun clockSeconds(raw: String?): Double? {
        val parts = raw?.trim()?.takeIf { it.isNotEmpty() }?.split(':') ?: return null
        if (parts.size > 3) return null
        var total = 0.0
        for ((i, p) in parts.withIndex()) {
            if (i < parts.size - 1 && '.' in p) return null
            val v = p.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return null
            total = total * 60 + v
        }
        return total
    }

    private val date = Regex("^(\\d{4})-(\\d{2})-(\\d{2})(?:[T ].*)?$")

    /** `yyyy-MM-dd` from a date or timestamp; null for anything else (year-only is not a date). */
    fun isoDate(raw: String?): String? {
        val m = date.matchEntire(raw?.trim() ?: return null) ?: return null
        val (y, mo, d) = m.destructured
        if (y == "0000" || runCatching { java.time.LocalDate.parse("$y-$mo-$d") }.isFailure) return null
        return "$y-$mo-$d"
    }
}
