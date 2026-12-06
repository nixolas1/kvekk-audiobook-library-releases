package app.mybooks.sources.plugins

import app.mybooks.sources.JsonPath
import app.mybooks.sources.SourceException
import app.mybooks.sources.TextSanitizer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * One entry of a record block's `extract` object: a bounded, declarative way to pull a catalog
 * value out of structured data that a plain path cannot reach. Not a language: no regexes, no
 * expressions, no code. Exactly these keys:
 *
 * - `from` (required): path to the values (`tags[]`, `creators[]`, `isAvailable`).
 * - `where` + `value`: when `from` selects objects, keep those whose `where.path` equals one of
 *   `where.equals`, and read `value` (a path inside each object). `value` alone reads it from every
 *   object. Without `value`, `from` must yield scalars.
 * - `append`: with `value`, also read this path from each object and add it after a space (`first_name` + `last_name`).
 * - `afterLast`: keep only values containing it and keep the text after its last occurrence (`https://x/details/id` -> `id`).
 * - `stripPrefix`: keep only values starting with it and remove it (`Narrator_Alex` -> `Alex`).
 * - `labels`: map exact scalar values (`"true"`, `"false"`) to display text; other values are dropped.
 * - `numeric`: keep only plain non-negative decimals (`7.99`), e.g. for prices.
 * - `prefix` / `suffix`: text added around each kept value (`"USD "` -> `USD 7.99`).
 * - `max`: at most this many distinct values (1..10, default 5).
 *
 * `labels` cannot be combined with `stripPrefix` or `numeric`.
 */
internal class FieldExtraction private constructor(
    private val from: JsonPath,
    private val whereKey: JsonPath?,
    private val whereEquals: Set<String>,
    private val value: JsonPath?,
    private val append: JsonPath?,
    private val afterLast: String?,
    private val stripPrefix: String?,
    private val labels: Map<String, String>?,
    private val numeric: Boolean,
    private val prefix: String,
    private val suffix: String,
    private val max: Int,
) {
    /** Distinct, sanitized values found in [o], in document order. Never throws on odd data. */
    fun apply(o: JsonObject): List<String> {
        val out = LinkedHashSet<String>()
        for (e in from.select(o).flatMap { if (it is JsonArray) it else listOf(it) }) {
            val raw = read(e) ?: continue
            val text = refine(raw.trim()) ?: continue
            val shown = TextSanitizer.line(prefix + text + suffix, MAX_TEXT)
            if (shown.isEmpty()) continue
            out += shown
            if (out.size >= max) break
        }
        return out.toList()
    }

    private fun read(e: JsonElement): String? {
        if (value == null) return JsonPath.ROOT.strings(e).firstOrNull()
        val obj = e as? JsonObject ?: return null
        if (whereKey != null && whereKey.strings(obj).none { it in whereEquals }) return null
        val main = value.strings(obj).firstOrNull() ?: return null
        val extra = append?.strings(obj)?.firstOrNull() ?: return main
        return "$main $extra"
    }

    private fun refine(raw: String): String? = when {
        afterLast != null -> raw.takeIf { afterLast in it }?.substringAfterLast(afterLast)?.trim()?.ifEmpty { null }
        labels != null -> labels[raw]
        stripPrefix != null -> raw.takeIf { it.startsWith(stripPrefix) }?.substring(stripPrefix.length)?.trim()?.ifEmpty { null }
        numeric -> raw.takeIf { NUMBER.matches(it) }
        else -> raw.ifEmpty { null }
    }

    companion object {
        /** Catalog fields `extract` may produce; each may be mapped by `fields` or `extract`, not both. */
        val TARGETS = setOf("id", "author", "narrator", "series", "tags", "priceLabel", "availabilityLabel")
        const val MAX_ENTRIES = 6
        private const val MAX_TEXT = 80
        private const val MAX_LABELS = 8
        private const val MAX_AFFIX = 20
        private const val DEFAULT_MAX = 5
        private val KEYS = setOf("from", "where", "value", "append", "afterLast", "stripPrefix", "labels", "numeric", "prefix", "suffix", "max")
        private val NUMBER = Regex("^\\d{1,7}(\\.\\d{1,2})?$")

        /** Parses and validates `block.extract` eagerly; throws [SourceException.InvalidPackage] on the first problem. */
        fun parseAll(raw: JsonElement?, what: String): Map<String, FieldExtraction> {
            if (raw == null) return emptyMap()
            val obj = raw as? JsonObject ?: bad("$what.extract must be an object")
            if (obj.size > MAX_ENTRIES) bad("$what.extract has more than $MAX_ENTRIES entries")
            return obj.mapValues { (target, spec) ->
                if (target !in TARGETS) bad("$what.extract.$target is not allowed; extract can build: ${TARGETS.sorted().joinToString()}")
                parse(spec as? JsonObject ?: bad("$what.extract.$target must be an object"), "$what.extract.$target")
            }
        }

        private fun parse(o: JsonObject, what: String): FieldExtraction {
            o.keys.firstOrNull { it !in KEYS }?.let { bad("$what.$it is not a known key; allowed: ${KEYS.sorted().joinToString()}") }
            val from = JsonPath.parse(string(o["from"], "$what.from") ?: bad("$what.from is required"), "$what.from")
            val value = string(o["value"], "$what.value")?.let { JsonPath.parse(it, "$what.value") }
            val append = string(o["append"], "$what.append")?.let { JsonPath.parse(it, "$what.append") }
            if (append != null && value == null) bad("$what.append requires value")
            val afterLast = string(o["afterLast"], "$what.afterLast")?.also { if (it.isEmpty() || it.length > 10) bad("$what.afterLast needs 1..10 characters") }

            var whereKey: JsonPath? = null
            var whereEquals = emptySet<String>()
            o["where"]?.let { w ->
                val wo = w as? JsonObject ?: bad("$what.where must be an object")
                wo.keys.firstOrNull { it != "path" && it != "equals" }?.let { bad("$what.where.$it is not a known key") }
                if (value == null) bad("$what.where requires value")
                whereKey = JsonPath.parse(string(wo["path"], "$what.where.path") ?: bad("$what.where.path is required"), "$what.where.path")
                val eq = (wo["equals"] as? JsonArray)?.map { string(it, "$what.where.equals") ?: bad("$what.where.equals entries must be strings") }
                    ?: bad("$what.where.equals must be an array of strings")
                if (eq.isEmpty() || eq.size > 5) bad("$what.where.equals needs 1..5 entries")
                whereEquals = eq.toSet()
            }

            val stripPrefix = string(o["stripPrefix"], "$what.stripPrefix")?.also { if (it.isEmpty() || it.length > 40) bad("$what.stripPrefix needs 1..40 characters") }
            val labels = o["labels"]?.let { l ->
                val lo = l as? JsonObject ?: bad("$what.labels must be an object")
                if (lo.isEmpty() || lo.size > MAX_LABELS) bad("$what.labels needs 1..$MAX_LABELS entries")
                lo.mapValues { (k, v) -> string(v, "$what.labels.$k")?.takeIf { it.isNotBlank() && it.length <= MAX_TEXT } ?: bad("$what.labels.$k must be 1..$MAX_TEXT characters") }
            }
            val numeric = when (val n = o["numeric"]) {
                null -> false
                is JsonPrimitive -> n.takeIf { !it.isString }?.content?.toBooleanStrictOrNull() ?: bad("$what.numeric must be true or false")
                else -> bad("$what.numeric must be true or false")
            }
            if (labels != null && (stripPrefix != null || numeric)) bad("$what.labels cannot be combined with stripPrefix or numeric")
            if (afterLast != null && (labels != null || stripPrefix != null || numeric)) bad("$what.afterLast cannot be combined with labels, stripPrefix or numeric")

            fun affix(key: String) = string(o[key], "$what.$key").orEmpty().also { if (it.length > MAX_AFFIX) bad("$what.$key is longer than $MAX_AFFIX characters") }
            val max = when (val m = o["max"]) {
                null -> DEFAULT_MAX
                is JsonPrimitive -> m.takeIf { !it.isString }?.content?.toIntOrNull()?.takeIf { it in 1..10 } ?: bad("$what.max must be an integer 1..10")
                else -> bad("$what.max must be an integer 1..10")
            }
            return FieldExtraction(from, whereKey, whereEquals, value, append, afterLast, stripPrefix, labels, numeric, affix("prefix"), affix("suffix"), max)
        }

        private fun string(e: JsonElement?, what: String): String? = when (e) {
            null -> null
            is JsonPrimitive -> e.takeIf { it.isString }?.content ?: bad("$what must be a string")
            else -> bad("$what must be a string")
        }

        private fun bad(reason: String): Nothing = throw SourceException.InvalidPackage(reason)
    }
}
