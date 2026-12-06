package app.mybooks.sources

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Pure URL/domain validation shared by built-in and declarative sources. */
object UrlPolicy {
    const val QUERY_PLACEHOLDER = "{query}"

    private val hostRegex = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$")
    private val numericTld = Regex("\\.[0-9]+$")
    private val blockedSuffixes = listOf(".local", ".localhost", ".internal", ".lan", ".home", ".onion", ".arpa")

    /** Returns null if [host] is acceptable as a declared domain, else the reason. */
    fun domainProblem(host: String): String? = when {
        host != host.lowercase() -> "domain '$host' must be lowercase"
        host.length > 253 -> "domain '$host' is too long"
        !hostRegex.matches(host) -> "domain '$host' must be a plain DNS name (no scheme, port, path, wildcard or IP)"
        numericTld.containsMatchIn(host) -> "domain '$host' looks like an IP address"
        blockedSuffixes.any { host.endsWith(it) } -> "domain '$host' is not a public name"
        else -> null
    }

    /**
     * Parses [raw] as an absolute https URL with no userinfo, no explicit port and no fragment.
     * Throws [SourceException.InvalidPackage] naming [what] on failure.
     */
    fun requireHttps(raw: String, what: String): HttpUrl {
        if (raw.any { it.isWhitespace() || it.isISOControl() }) bad(what, "contains whitespace or control characters")
        val url = raw.toHttpUrlOrNull() ?: bad(what, "is not a valid URL")
        if (!url.isHttps) bad(what, "must use https")
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) bad(what, "must not contain credentials")
        if (url.port != 443) bad(what, "must not use a non-default port")
        if (url.fragment != null) bad(what, "must not have a fragment")
        domainProblem(url.host)?.let { bad(what, it) }
        return url
    }

    /** Like [requireHttps] but additionally requires the host to be in [allowedHosts]. */
    fun requireAllowedHttps(raw: String, allowedHosts: Set<String>, what: String): HttpUrl {
        val url = requireHttps(raw, what)
        if (url.host !in allowedHosts) bad(what, "host '${url.host}' is not a declared domain")
        return url
    }

    /** Non-throwing form for untrusted response data; null if rejected. */
    fun allowedHttpsOrNull(raw: String?, allowedHosts: Set<String>): String? {
        if (raw.isNullOrBlank()) return null
        return try {
            requireAllowedHttps(raw.trim(), allowedHosts, "url").toString()
        } catch (_: SourceException.InvalidPackage) {
            null
        }
    }

    /**
     * Validates a search template: https, allowed host, and `{query}` only inside the query string.
     * The host and path therefore never depend on user input.
     */
    fun validateSearchTemplate(template: String, allowedHosts: Set<String>): HttpUrl {
        val qIdx = template.indexOf('?')
        val beforeQuery = if (qIdx < 0) template else template.substring(0, qIdx)
        if (qIdx < 0 || QUERY_PLACEHOLDER in beforeQuery) {
            throw SourceException.InvalidPackage("search.url must contain $QUERY_PLACEHOLDER only after '?'")
        }
        if (QUERY_PLACEHOLDER !in template.substring(qIdx)) {
            throw SourceException.InvalidPackage("search.url must contain $QUERY_PLACEHOLDER")
        }
        return requireAllowedHttps(template.replace(QUERY_PLACEHOLDER, "x"), allowedHosts, "search.url")
    }

    /** Percent-encodes [query] as a single query-component value (spaces as %20). */
    fun encodeQuery(query: String): String {
        val sb = StringBuilder()
        for (b in query.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val unreserved = (c in 'A'.code..'Z'.code) || (c in 'a'.code..'z'.code) ||
                (c in '0'.code..'9'.code) || c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
            if (unreserved) sb.append(c.toChar()) else sb.append('%').append("%02X".format(c))
        }
        return sb.toString()
    }

    fun expandSearch(template: String, query: String): String = template.replace(QUERY_PLACEHOLDER, encodeQuery(query))

    private fun bad(what: String, why: String): Nothing = throw SourceException.InvalidPackage("$what $why")
}
