package app.mybooks.sources.plugins

import app.mybooks.sources.SourceException
import app.mybooks.sources.UrlPolicy

/**
 * A URL template with a fixed `https://host` origin and `{name}` placeholders in the path or in
 * query *values* only. Not a language: placeholders are plain substitutions, encoded for their
 * URL context.
 *
 * - `{name}` in a path: one segment, percent-encoded (so `/`, `?`, `#`, `..` cannot escape it).
 * - `{name:path}`: a multi-segment value such as `/works/OL1W` or `disc 1/track.mp3`. Must fill whole
 *   segments (`.../{name:path}` at the end of the path); each segment is encoded individually and
 *   empty, `.` and `..` segments are rejected.
 * - `{name}` after `=` in the query: one complete encoded value.
 *
 * The host can never depend on data, and the expanded URL is re-validated against the declared
 * domains. [expand] returns null when a value is missing or unsafe, so callers drop the field.
 */
class UrlTemplate private constructor(
    val source: String,
    private val parts: List<Part>,
    val host: String,
    val placeholders: Set<String>,
) {
    private sealed interface Part {
        data class Text(val text: String) : Part
        data class Var(val name: String, val multiSegment: Boolean, val inQuery: Boolean) : Part
    }

    /** Null if any placeholder has no usable value or the result is not a safe URL on [allowedHosts]. */
    fun expand(allowedHosts: Set<String>, value: (String) -> String?): String? {
        val sb = StringBuilder()
        for (p in parts) {
            when (p) {
                is Part.Text -> sb.append(p.text)
                is Part.Var -> {
                    val raw = value(p.name)?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_VALUE } ?: return null
                    sb.append(
                        when {
                            p.inQuery -> UrlPolicy.encodeQuery(raw)
                            p.multiSegment -> encodePath(raw) ?: return null
                            else -> if (raw == "." || raw == "..") return null else UrlPolicy.encodeQuery(raw)
                        },
                    )
                }
            }
        }
        val out = sb.toString()
        if (out.length > MAX_URL) return null
        // A literal '.' next to a '.' value could still spell a dot segment; check the final path.
        val path = out.substring(out.indexOf('/', ORIGIN.length).takeIf { it >= 0 } ?: return null).substringBefore('?')
        if (path.split('/').any { it == "." || it == ".." }) return null
        return try {
            val url = UrlPolicy.requireAllowedHttps(out, allowedHosts, "url")
            if (url.host != host) null else url.toString()
        } catch (_: SourceException.InvalidPackage) {
            null
        }
    }

    private fun encodePath(raw: String): String? {
        val segments = raw.removePrefix("/").split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        return segments.joinToString("/") { UrlPolicy.encodeQuery(it) }
    }

    companion object {
        const val MAX_VALUE = 500
        const val MAX_URL = 2048
        private const val ORIGIN = "https://"
        private val placeholder = Regex("\\{([A-Za-z][A-Za-z0-9_]{0,31})(:path)?\\}")

        /**
         * Validates eagerly. [allowedVars] are the only placeholder names permitted; every other
         * name, stray brace, non-https scheme, fragment, undeclared host or placeholder in the
         * authority/query key throws [SourceException.InvalidPackage] naming [what].
         */
        fun parse(template: String, allowedHosts: Set<String>, allowedVars: Set<String>, what: String): UrlTemplate {
            fun bad(why: String): Nothing = throw SourceException.InvalidPackage("$what $why")
            if (!template.startsWith(ORIGIN)) bad("must be an https:// URL template")
            if ('#' in template) bad("must not contain a fragment")
            val slash = template.indexOf('/', ORIGIN.length)
            if (slash < 0) bad("must have a path after the host")
            if ('{' in template.substring(0, slash) || '}' in template.substring(0, slash)) bad("must not use placeholders in the host")
            val queryAt = template.indexOf('?').let { if (it < 0) Int.MAX_VALUE else it }

            val parts = ArrayList<Part>()
            val names = LinkedHashSet<String>()
            var last = 0
            for (m in placeholder.findAll(template)) {
                val name = m.groupValues[1]
                val multi = m.groupValues[2].isNotEmpty()
                val inQuery = m.range.first > queryAt
                if (name !in allowedVars) bad("uses unknown placeholder {$name}; allowed: ${allowedVars.sorted().joinToString { "{$it}" }}")
                if (m.range.first < queryAt && multi) {
                    val before = template[m.range.first - 1]
                    val after = template.getOrNull(m.range.last + 1)
                    if (before != '/' || (after != null && after != '?')) bad("{$name:path} must fill the whole last path segments")
                }
                if (inQuery) {
                    if (multi) bad("{$name:path} is only allowed in the path")
                    val after = template.getOrNull(m.range.last + 1)
                    if (template[m.range.first - 1] != '=' || (after != null && after != '&')) {
                        bad("{$name} in the query must be a whole parameter value (…=" + "{$name}&…)")
                    }
                }
                val literal = template.substring(last, m.range.first)
                if ('{' in literal || '}' in literal) bad("has a malformed placeholder")
                parts += Part.Text(literal)
                parts += Part.Var(name, multi, inQuery)
                names += name
                last = m.range.last + 1
            }
            val tail = template.substring(last)
            if ('{' in tail || '}' in tail) bad("has a malformed placeholder")
            parts += Part.Text(tail)

            // Shape check: substitute a harmless value and validate like any other URL.
            val dummy = parts.joinToString("") { if (it is Part.Text) it.text else "x" }
            val host = UrlPolicy.requireAllowedHttps(dummy, allowedHosts, what).host
            return UrlTemplate(template, parts.filter { !(it is Part.Text && it.text.isEmpty()) }, host, names)
        }
    }
}
