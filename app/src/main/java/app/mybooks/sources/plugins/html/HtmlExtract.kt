package app.mybooks.sources.plugins.html

import app.mybooks.sources.SourceException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.Evaluator
import org.jsoup.select.QueryParser
import org.jsoup.select.Selector

private fun budgetExceeded(): Nothing = throw SourceException.SourceChanged("Source field exceeds its output budget.")
private fun boundedValues(values: Sequence<String>): List<String> {
    val out = ArrayList<String>()
    var chars = 0
    for (value in values) {
        chars += value.length
        if (out.size >= HtmlFieldSpec.MAX_MATCHES || value.length > HtmlFieldSpec.MAX_VALUE || chars > 256_000) budgetExceeded()
        out.add(value)
    }
    return out
}

/** A CSS selector that was compiled and bounds-checked at install time. */
internal class HtmlSelector private constructor(val source: String, private val evaluator: Evaluator) {
    fun select(root: Element): List<Element> = Selector.select(evaluator, root)
    fun first(root: Element): Element? = select(root).firstOrNull()
    fun matches(root: Element): Boolean = first(root) != null

    companion object {
        const val MAX_LENGTH = 512
        private val forbidden = listOf("~=", ":matches")

        /** Throws [SourceException.InvalidPackage] naming [what] if [raw] is unsafe or not valid jsoup syntax. */
        fun compile(raw: String, what: String): HtmlSelector {
            val q = raw.trim()
            if (q.isEmpty()) bad(what, "must not be empty")
            if (q.length > MAX_LENGTH) bad(what, "is longer than $MAX_LENGTH characters")
            if (q.any { it.isISOControl() }) bad(what, "contains control characters")
            val lower = q.lowercase()
            forbidden.firstOrNull { it in lower }?.let { bad(what, "must not use regular-expression selectors ($it)") }
            if (Regex(":has\\(").findAll(lower).count() > 2 || Regex(":not\\(").findAll(lower).count() > 3) {
                bad(what, "nests :has/:not too deeply")
            }
            val ev = try {
                QueryParser.parse(q)
            } catch (e: RuntimeException) {
                bad(what, "is not a valid CSS selector")
            }
            return HtmlSelector(q, ev)
        }
    }
}

/** How a matched element becomes text. */
internal enum class TextMode {
    /** Normalized visible text (jsoup `text()`). */
    TEXT,

    /** Only the element's direct text nodes. */
    OWN,

    /** Un-normalized text: `<br>` becomes a newline and U+00A0 (&nbsp;) is kept, so labels can be split on it. */
    RAW,
}

/** A bounded, static string transform. No code, no regular expressions. */
internal sealed interface HtmlTransform {
    /** Maps one value to zero or more values. */
    fun apply(value: String): List<String>

    object Trim : HtmlTransform {
        override fun apply(value: String) = listOf(value.trim())
    }

    object Lowercase : HtmlTransform {
        override fun apply(value: String) = listOf(value.lowercase(java.util.Locale.ROOT))
    }

    class Prefix(private val text: String) : HtmlTransform {
        override fun apply(value: String) = if (value.isBlank()) emptyList() else listOf(text + value)
    }

    class Suffix(private val text: String) : HtmlTransform {
        override fun apply(value: String) = if (value.isBlank()) emptyList() else listOf(value + text)
    }

    class Replace(private val from: String, private val to: String) : HtmlTransform {
        override fun apply(value: String) = listOf(buildString {
            var at = 0
            while (at < value.length) {
                val next = value.indexOf(from, at)
                val end = if (next < 0) value.length else next
                if (length + end - at + (if (next < 0) 0 else to.length) > HtmlFieldSpec.MAX_VALUE) budgetExceeded()
                append(value, at, end)
                if (next < 0) break
                append(to)
                at = next + from.length
            }
        })
    }

    class StripPrefix(private val text: String) : HtmlTransform {
        override fun apply(value: String) = listOf(value.removePrefix(text))
    }

    class StripSuffix(private val text: String) : HtmlTransform {
        override fun apply(value: String) = listOf(value.removeSuffix(text))
    }

    /** Text between [start] and [end]. An absent [start] drops the value; an absent [end] means "to the end". */
    class Between(private val start: String?, private val end: String?) : HtmlTransform {
        override fun apply(value: String): List<String> {
            var from = 0
            if (start != null) {
                val i = value.indexOf(start)
                if (i < 0) return emptyList()
                from = i + start.length
            }
            var to = value.length
            if (end != null) {
                val j = value.indexOf(end, from)
                if (j >= 0) to = j
            }
            return listOf(value.substring(from, to))
        }
    }

    /**
     * Splits at the first/last [separator]. [after] picks the tail instead of the head. When the separator is missing
     * (or at either edge) the head is the whole value and the tail is dropped: `Title - Author` → title / author.
     */
    class SplitAt(private val separator: String, private val last: Boolean, private val after: Boolean) : HtmlTransform {
        override fun apply(value: String): List<String> {
            val t = value.trim()
            val i = if (last) t.lastIndexOf(separator) else t.indexOf(separator)
            val usable = i > 0 && i + separator.length < t.length
            return when {
                !usable -> if (after) emptyList() else listOf(t)
                after -> listOf(t.substring(i + separator.length).trim())
                else -> listOf(t.substring(0, i).trim())
            }
        }
    }

    /** Expands one value into many on any of [separators]; blanks are dropped. */
    class Split(private val separators: List<String>) : HtmlTransform {
        override fun apply(value: String): List<String> {
            var parts = listOf(value)
            for (s in separators) parts = boundedValues(parts.asSequence().flatMap { it.splitToSequence(s) })
            return parts.map { it.trim() }.filter { it.isNotEmpty() }
        }
    }

    class MaxLength(private val max: Int) : HtmlTransform {
        override fun apply(value: String) = listOf(value.take(max))
    }

    /** "File Size: 7.42 GBs" → bytes as decimal text (binary units); dropped when no `<number> <KB|MB|GB|TB>` is present. */
    object SizeToBytes : HtmlTransform {
        override fun apply(value: String): List<String> {
            val s = value.take(500)
            var i = 0
            while (i < s.length) {
                if (s[i].isDigit()) {
                    var j = i
                    while (j < s.length && (s[j].isDigit() || s[j] == '.')) j++
                    val num = s.substring(i, j).toDoubleOrNull()
                    var k = j
                    while (k < s.length && s[k] == ' ') k++
                    val unit = s.substring(k).take(2).uppercase()
                    val shift = when (unit) { "KB" -> 10; "MB" -> 20; "GB" -> 30; "TB" -> 40; else -> -1 }
                    if (num != null && shift >= 0) return listOf((num * (1L shl shift)).toLong().coerceAtLeast(0).toString())
                    i = j
                } else i++
            }
            return emptyList()
        }
    }

    companion object {
        const val MAX_TRANSFORMS = 8
        const val MAX_LITERAL = 120
        private val TYPES = setOf(
            "trim", "lowercase", "prefix", "suffix", "replace", "stripPrefix", "stripSuffix",
            "between", "splitFirst", "splitLast", "split", "maxLength", "sizeToBytes",
        )

        fun parse(e: JsonElement, what: String): HtmlTransform {
            val o = e as? JsonObject ?: (e as? JsonPrimitive)?.takeIf { it.isString }?.let { JsonObject(mapOf("type" to it)) }
                ?: bad(what, "must be an object with a 'type'")
            val type = o.str("type") ?: bad(what, "needs a 'type'")
            if (type !in TYPES) bad(what, "unknown transform '$type'")
            fun lit(key: String): String {
                val v = o.str(key) ?: bad(what, "$type needs '$key'")
                if (v.isEmpty()) bad(what, "$type '$key' must not be empty")
                if (v.length > MAX_LITERAL) bad(what, "$type '$key' is longer than $MAX_LITERAL characters")
                return v
            }
            return when (type) {
                "trim" -> Trim
                "lowercase" -> Lowercase
                "sizeToBytes" -> SizeToBytes
                "prefix" -> Prefix(lit("text"))
                "suffix" -> Suffix(lit("text"))
                "stripPrefix" -> StripPrefix(lit("text"))
                "stripSuffix" -> StripSuffix(lit("text"))
                "replace" -> Replace(lit("from"), o.str("to").orEmpty().also { if (it.length > MAX_LITERAL) bad(what, "replace 'to' is too long") })
                "between" -> {
                    val s = o.str("start")?.also { if (it.isEmpty() || it.length > MAX_LITERAL) bad(what, "between 'start' is invalid") }
                    val en = o.str("end")?.also { if (it.isEmpty() || it.length > MAX_LITERAL) bad(what, "between 'end' is invalid") }
                    if (s == null && en == null) bad(what, "between needs 'start' or 'end'")
                    Between(s, en)
                }
                "splitFirst", "splitLast" -> {
                    val part = o.str("part") ?: "before"
                    if (part != "before" && part != "after") bad(what, "$type 'part' must be before or after")
                    SplitAt(lit("separator"), last = type == "splitLast", after = part == "after")
                }
                "split" -> {
                    val seps = (o["separators"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }
                        ?: bad(what, "split needs 'separators'")
                    if (seps.isEmpty() || seps.size > 4 || seps.any { it.isEmpty() || it.length > MAX_LITERAL }) bad(what, "split needs 1..4 short separators")
                    Split(seps)
                }
                else -> {
                    val n = (o["max"] as? JsonPrimitive)?.intOrNull ?: bad(what, "maxLength needs 'max'")
                    if (n !in 1..4000) bad(what, "maxLength 'max' must be 1..4000")
                    MaxLength(n)
                }
            }
        }
    }
}

/**
 * Declarative "where is this value" rule, evaluated against a scope element.
 *
 * JSON: a selector string, or `{ "selector", "attr", "text": "text|own|raw", "pick": "first|last|all",
 * "transforms": [...], "fallbacks": [spec...], "parts": [spec...], "join": " · " }`. With no `selector` the scope element itself is
 * used. `parts` values are concatenated in order; `join` collapses the values into one string. `attr` reads that attribute
 * (otherwise text).
 */
internal class HtmlFieldSpec private constructor(
    private val selector: HtmlSelector?,
    val attr: String?,
    private val textMode: TextMode,
    private val pick: String,
    private val transforms: List<HtmlTransform>,
    private val fallbacks: List<HtmlFieldSpec>,
    private val parts: List<HtmlFieldSpec>,
    private val join: String?,
) {
    /** All non-blank values; empty when nothing matched. */
    fun values(scope: Element): List<String> {
        val out = own(scope)
        if (out.isNotEmpty()) return out
        for (f in fallbacks) f.values(scope).takeIf { it.isNotEmpty() }?.let { return it }
        return emptyList()
    }

    fun first(scope: Element): String? = values(scope).firstOrNull()

    /** External public covers may only be the original src of an actual image element. */
    fun unmodifiedImageSource(scope: Element): String? {
        if (attr != "src" || transforms.isNotEmpty() || fallbacks.isNotEmpty() || parts.isNotEmpty() || join != null || pick != "first") return null
        val element = selector?.first(scope) ?: scope
        return element.takeIf { it.normalName() == "img" }?.attr("src")?.trim()?.takeIf { it.length <= MAX_VALUE }
    }

    private fun own(scope: Element): List<String> {
        var values: List<String> = if (parts.isNotEmpty()) {
            boundedValues(parts.asSequence().flatMap { it.values(scope).asSequence() })
        } else {
            val matched = when {
                selector == null -> listOf(scope)
                pick == "all" -> selector.select(scope).take(MAX_MATCHES)
                pick == "last" -> listOfNotNull(selector.select(scope).lastOrNull())
                else -> listOfNotNull(selector.first(scope))
            }
            boundedValues(matched.asSequence().mapNotNull { read(it) })
        }
        for (t in transforms) values = boundedValues(values.asSequence().flatMap { t.apply(it).asSequence() })
        values = values.map { it.trim() }.filter { it.isNotEmpty() }
        if (join != null && values.isNotEmpty()) {
            val joinedSize = values.sumOf { it.length.toLong() } + join.length.toLong() * (values.size - 1)
            if (joinedSize > MAX_VALUE) budgetExceeded()
            values = listOf(values.joinToString(join))
        }
        return values
    }

    private fun read(e: Element): String? {
        if (attr != null) return e.attr(attr).takeIf { it.isNotEmpty() }?.take(MAX_VALUE)
        return when (textMode) {
            TextMode.TEXT -> e.text()
            TextMode.OWN -> e.ownText()
            TextMode.RAW -> rawText(e)
        }.take(MAX_VALUE)
    }

    private fun rawText(e: Element): String {
        val sb = StringBuilder()
        val pending = java.util.ArrayDeque<Node>()
        pending.add(e)
        var visited = 0
        while (pending.isNotEmpty() && sb.length < MAX_VALUE) {
            if (++visited > 100_000) budgetExceeded()
            val node = pending.removeLast()
            when {
                node is TextNode -> sb.append(node.wholeText.take(MAX_VALUE - sb.length))
                node is Element && node.tagName() == "br" -> sb.append('\n')
                else -> for (i in node.childNodeSize() - 1 downTo 0) pending.add(node.childNode(i))
            }
        }
        return sb.toString()
    }

    companion object {
        const val MAX_MATCHES = 200
        const val MAX_VALUE = 20_000
        const val MAX_PARTS = 6
        const val MAX_FALLBACKS = 4
        private val ATTR = Regex("^[A-Za-z][A-Za-z0-9:_-]{0,40}$")

        fun parse(e: JsonElement, what: String, depth: Int = 0): HtmlFieldSpec {
            if (depth > 2) bad(what, "is nested too deeply")
            if (e is JsonPrimitive && e.isString) return HtmlFieldSpec(HtmlSelector.compile(e.content, what), null, TextMode.TEXT, "first", emptyList(), emptyList(), emptyList(), null)
            val o = e as? JsonObject ?: bad(what, "must be a selector string or an object")
            val allowed = setOf("selector", "attr", "text", "pick", "transforms", "fallbacks", "parts", "join")
            o.keys.firstOrNull { it !in allowed }?.let { bad(what, "has unknown key '$it'") }
            val sel = o.str("selector")?.let { HtmlSelector.compile(it, "$what.selector") }
            val attr = o.str("attr")?.also { if (!ATTR.matches(it)) bad(what, "attr is not a plain attribute name") }
            val mode = when (val m = o.str("text") ?: "text") {
                "text" -> TextMode.TEXT
                "own" -> TextMode.OWN
                "raw" -> TextMode.RAW
                else -> bad(what, "text must be text, own or raw (not '$m')")
            }
            val pick = o.str("pick") ?: "first"
            if (pick !in setOf("first", "last", "all")) bad(what, "pick must be first, last or all")
            val tr = (o["transforms"] as? JsonArray)?.mapIndexed { i, t -> HtmlTransform.parse(t, "$what.transforms[$i]") }.orEmpty()
            if (tr.size > HtmlTransform.MAX_TRANSFORMS) bad(what, "has more than ${HtmlTransform.MAX_TRANSFORMS} transforms")
            val fb = (o["fallbacks"] as? JsonArray)?.mapIndexed { i, f -> parse(f, "$what.fallbacks[$i]", depth + 1) }.orEmpty()
            if (fb.size > MAX_FALLBACKS) bad(what, "has more than $MAX_FALLBACKS fallbacks")
            val parts = (o["parts"] as? JsonArray)?.mapIndexed { i, f -> parse(f, "$what.parts[$i]", depth + 1) }.orEmpty()
            if (parts.size > MAX_PARTS) bad(what, "has more than $MAX_PARTS parts")
            val join = o.str("join")?.also { if (it.length > 20) bad(what, "join is too long") }
            if (sel == null && parts.isEmpty() && attr == null && tr.isEmpty()) bad(what, "needs a selector, parts or attr")
            return HtmlFieldSpec(sel, attr, mode, pick, tr, fb, parts, join)
        }
    }
}

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.strings(key: String, what: String, max: Int, maxLen: Int = 200): List<String>? {
    val a = this[key] as? JsonArray ?: return null
    if (a.size > max) bad(what, "has more than $max entries")
    return a.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.also { s -> if (s.isEmpty() || s.length > maxLen) bad(what, "has an empty or overlong entry") } ?: bad(what, "entries must be strings") }
}

internal fun bad(what: String, why: String): Nothing = throw SourceException.InvalidPackage("$what $why")
