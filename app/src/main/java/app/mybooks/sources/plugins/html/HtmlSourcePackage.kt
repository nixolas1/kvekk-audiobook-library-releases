package app.mybooks.sources.plugins.html

import app.mybooks.sources.AudiobookDbSource
import app.mybooks.sources.SourceException
import app.mybooks.sources.SourceInfo
import app.mybooks.sources.SourcePermissions
import app.mybooks.sources.TextSanitizer
import app.mybooks.sources.UrlPolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl

/** Where cover images may come from. */
enum class CoverPolicy {
    /** Only the declared domains. */
    DECLARED,

    /** Any public https host (what the compiled AudiobookBay source always allowed); no credentials or ports. */
    ANY_HTTPS,
}

/** `/<prefix><segment><suffix>` book paths. The segment uses a fixed URL-path character set and never contains `/`. */
internal class BookPathRule(val prefix: String, val suffix: String, val maxSegment: Int) {
    fun matches(path: String): Boolean {
        if (!path.startsWith(prefix) || !path.endsWith(suffix) || path.length < prefix.length + suffix.length + 1) return false
        val segment = path.substring(prefix.length, path.length - suffix.length)
        if (segment.isEmpty() || segment.length > maxSegment) return false
        if (segment.any { it !in SEGMENT_CHARS }) return false
        val lower = segment.lowercase()
        return ".." !in lower && "%2e" !in lower && "%2f" !in lower && "%5c" !in lower
    }

    companion object {
        private val SEGMENT_CHARS: Set<Char> =
            (('A'..'Z') + ('a'..'z') + ('0'..'9') + "%._~!$&'()*+,;=:@-".toList()).toSet()
    }
}

internal class HtmlSearchConfig(
    val urlTemplate: String,
    val lowercaseQuery: Boolean,
    val plusEncoding: Boolean,
    val recognize: HtmlSelector?,
    val loginRequired: HtmlSelector?,
    val item: HtmlSelector,
    val maxResults: Int,
    val id: HtmlFieldSpec,
    val title: HtmlFieldSpec,
    val author: HtmlFieldSpec?,
    val description: HtmlFieldSpec?,
    val cover: HtmlFieldSpec?,
    val series: HtmlFieldSpec?,
    val tags: HtmlFieldSpec?,
    val sizeBytes: HtmlFieldSpec?,
    val language: HtmlFieldSpec?,
    val uploadDate: HtmlFieldSpec?,
    val seeders: HtmlFieldSpec?,
)

internal class HtmlTableConfig(val rows: HtmlSelector, val label: HtmlSelector, val value: HtmlSelector)

internal class HtmlDetailConfig(
    val recognize: HtmlSelector,
    val loginRequired: HtmlSelector?,
    val title: HtmlFieldSpec,
    val magnet: HtmlSelector?,
    val table: HtmlTableConfig,
    val infoHashLabels: Set<String>,
    val trackerLabels: Set<String>,
    val trackerSchemes: Set<String>,
    val maxTrackers: Int,
)

/** One condition on a protected page; see [HtmlSourcePackage] for the JSON. */
internal sealed interface HtmlRule {
    class Selector(val selector: HtmlSelector, val minCount: Int) : HtmlRule
    class TextAny(val words: List<String>, val minMatches: Int) : HtmlRule
    class All(val rules: List<HtmlRule>) : HtmlRule
}

internal class HtmlVerifyConfig(
    val url: HttpUrl,
    val authenticated: List<HtmlRule>,
    val loginHints: List<String>,
    val loginForms: List<HtmlSelector>,
    val passwordForm: HtmlSelector,
)

internal class HtmlAuthConfig(
    val loginUrl: HttpUrl,
    val cookieHosts: Set<String>,
    val form: HtmlSelector,
    val username: HtmlSelector,
    val password: HtmlSelector,
    val hidden: HtmlSelector,
    val imageSubmit: HtmlSelector?,
    val challengeMarkers: List<String>,
    val challengeNotice: HtmlSelector?,
    val challengeWords: List<String>,
    val verify: HtmlVerifyConfig,
    val logoutLink: HtmlSelector?,
    val recheckSeconds: Int,
) {
    /** Cookie-store key. Fixed to `<id>.session` so a plugin can never read another provider's secret. */
    fun secretKey(id: String) = "$id.session"
}

/**
 * Validated installable source package (protocolVersion 1, execution `declarative-html`): CSS selectors, attribute/text
 * reads and bounded static transforms over server-rendered HTML. No code, scripts, regular expressions or headers.
 *
 * ```json
 * {
 *   "id": "example.books", "name": "…", "description": "…", "version": "1.0.0",
 *   "protocolVersion": 1, "execution": "declarative-html",
 *   "capabilities": ["catalog.search", "acquisition.resolve", "account.sign-in"],
 *   "domains": ["example.org"], "baseUrl": "https://example.org/",
 *   "coverPolicy": "declared" | "any-https",
 *   "bookPath": { "prefix": "/book/", "suffix": "/", "maxSegment": 300 },
 *   "search": { "url": "https://example.org/?s={query}", "lowercaseQuery": true, "queryEncoding": "plus"|"percent",
 *               "recognize": "h1.title", "loginRequired": "form input[type=password]",
 *               "item": "div.post", "maxResults": 50,
 *               "fields": { "id": spec, "title": spec, "author": spec, "description": spec, "cover": spec,
 *                           "series": spec, "tags": spec, "sizeBytes": spec } },
 *   "detail": { "recognize": "h1", "title": spec, "loginRequired": selector, "magnet": "a[href^=magnet:]",
 *               "table": { "rows": "table tr", "label": "td:nth-child(1)", "value": "td:nth-child(2)" },
 *               "infoHashLabels": ["info hash"], "trackerLabels": ["tracker"], "maxTrackers": 12 },
 *   "authentication": { "type": "html-form", … see [HtmlAuthConfig] }
 * }
 * ```
 * A `spec` is a selector string or an object (see [HtmlFieldSpec]). Book ids are always the book's URL path on [baseUrl].
 */
class HtmlSourcePackage private constructor(
    val id: String,
    val name: String,
    val description: String,
    val version: String,
    val domains: List<String>,
    val baseUrl: HttpUrl,
    val capabilities: List<String>,
    val coverPolicy: CoverPolicy,
    internal val bookPath: BookPathRule,
    internal val search: HtmlSearchConfig,
    internal val detail: HtmlDetailConfig?,
    internal val auth: HtmlAuthConfig?,
) {
    val info get() = SourceInfo(id, name, description, builtIn = false)
    val permissions get() = SourcePermissions(domains, capabilities, coverPolicy == CoverPolicy.ANY_HTTPS)
    internal val hosts: Set<String> get() = domains.toSet()

    /** The book path (`/prefix/slug/`) for a link, or null if it is not a valid book on a declared domain. */
    internal fun bookId(href: String, pageUrl: HttpUrl = baseUrl): String? {
        val url = pageUrl.resolve(href.trim()) ?: return null
        if (!url.isHttps || url.host !in hosts || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        if (url.query != null || url.fragment != null) return null
        return url.encodedPath.takeIf { bookPath.matches(it) }
    }

    /** A stored book id: a bare path, not a URL. */
    internal fun isBookId(id: String) = id.startsWith("/") && !id.startsWith("//") && bookPath.matches(id)

    companion object {
        const val PROTOCOL_VERSION = 1
        const val EXECUTION = "declarative-html"
        const val CAP_SEARCH = "catalog.search"
        const val CAP_RESOLVE = "acquisition.resolve"
        const val CAP_SIGN_IN = "account.sign-in"
        const val AUTH_FORM = "html-form"
        const val MAX_PACKAGE_BYTES = 64 * 1024
        const val MAX_DOMAINS = 8
        private val idRegex = Regex("^[a-z0-9][a-z0-9._-]{2,63}$")
        private val versionRegex = Regex("^[0-9A-Za-z][0-9A-Za-z.+-]{0,31}$")
        private val CAPS = setOf(CAP_SEARCH, CAP_RESOLVE, CAP_SIGN_IN)

        /** Compiled providers whose ids (and therefore secret-key namespaces) a plugin may not take. */
        private val RESERVED_IDS = setOf("audible", "audible.owned")

        /** Throws [SourceException.InvalidPackage] with the first problem found. */
        fun parse(json: String): HtmlSourcePackage {
            if (json.toByteArray(Charsets.UTF_8).size > MAX_PACKAGE_BYTES) bad("package", "is larger than ${MAX_PACKAGE_BYTES / 1024} KB")
            val root = try {
                app.mybooks.sources.SourceJson.parse(json) as? JsonObject ?: bad("package", "top level must be an object")
            } catch (e: SourceException) {
                throw e
            } catch (e: Exception) {
                bad("package", "is not valid JSON")
            }
            val id = root.req("id")
            if (!idRegex.matches(id)) bad("id", "must match ${idRegex.pattern}")
            if (id == AudiobookDbSource.ID || id in RESERVED_IDS) throw SourceException.ProtectedSource(id)
            val name = TextSanitizer.line(root.req("name"), 60).ifEmpty { bad("name", "is empty") }
            val description = TextSanitizer.line(root.str("description"), 300)
            val version = root.req("version")
            if (!versionRegex.matches(version)) bad("version", "is malformed")
            if ((root["protocolVersion"] as? JsonPrimitive)?.intOrNull != PROTOCOL_VERSION) bad("protocolVersion", "must be $PROTOCOL_VERSION")
            if (root.str("execution") != EXECUTION) bad("execution", "must be \"$EXECUTION\"; scripts and code are not supported")

            val caps = root.strings("capabilities", "capabilities", 8) ?: bad("capabilities", "must be an array")
            caps.firstOrNull { it !in CAPS }?.let { bad("capabilities", "has unsupported capability '$it'") }
            if (caps.toSet().size != caps.size) bad("capabilities", "has duplicates")
            if (CAP_SEARCH !in caps) bad("capabilities", "must include $CAP_SEARCH")

            val domains = root.strings("domains", "domains", MAX_DOMAINS, 253) ?: bad("domains", "must be an array")
            if (domains.isEmpty()) bad("domains", "must list 1..$MAX_DOMAINS hosts")
            if (domains.toSet().size != domains.size) bad("domains", "has duplicates")
            domains.forEach { d -> UrlPolicy.domainProblem(d)?.let { bad("domains", it) } }
            val hosts = domains.toSet()
            val base = UrlPolicy.requireAllowedHttps(root.req("baseUrl"), hosts, "baseUrl")
            if (base.encodedPath != "/") bad("baseUrl", "must be an origin (path '/')")

            val cover = when (val c = root.str("coverPolicy") ?: "declared") {
                "declared" -> CoverPolicy.DECLARED
                "any-https" -> CoverPolicy.ANY_HTTPS
                else -> bad("coverPolicy", "must be declared or any-https (not '$c')")
            }

            val bp = root["bookPath"] as? JsonObject ?: bad("bookPath", "must be an object")
            val prefix = bp.req("prefix")
            val suffix = bp.str("suffix") ?: ""
            val maxSeg = (bp["maxSegment"] as? JsonPrimitive)?.intOrNull ?: 300
            if (!prefix.startsWith("/") || prefix.startsWith("//") || '\\' in prefix || prefix.length > 80 || prefix.any { it.isWhitespace() || it == '?' || it == '#' || it.isISOControl() }) bad("bookPath.prefix", "must be a path starting with /")
            if (suffix.length > 20 || '\\' in suffix || suffix.any { it.isWhitespace() || it == '?' || it == '#' || it.isISOControl() }) bad("bookPath.suffix", "is invalid")
            if (maxSeg !in 1..500) bad("bookPath.maxSegment", "must be 1..500")
            val rule = BookPathRule(prefix, suffix, maxSeg)

            val auth = (root["authentication"] as? JsonObject)?.let { parseAuth(it, hosts, base) }
            if ((CAP_SIGN_IN in caps) != (auth != null)) bad("authentication", "must be declared exactly when $CAP_SIGN_IN is a capability")
            val search = parseSearch(root["search"] as? JsonObject ?: bad("search", "must be an object"), hosts, base)
            val detail = (root["detail"] as? JsonObject)?.let { parseDetail(it) }
            if ((CAP_RESOLVE in caps) != (detail != null)) bad("detail", "must be declared exactly when $CAP_RESOLVE is a capability")
            return HtmlSourcePackage(id, name, description, version, domains, base, caps, cover, rule, search, detail, auth)
        }

        private fun parseSearch(o: JsonObject, hosts: Set<String>, base: HttpUrl): HtmlSearchConfig {
            val template = o.req("url")
            val host = UrlPolicy.validateSearchTemplate(template, hosts).host
            if (host != base.host) bad("search.url", "host '$host' must equal baseUrl host '${base.host}'")
            val enc = o.str("queryEncoding") ?: "percent"
            if (enc != "plus" && enc != "percent") bad("search.queryEncoding", "must be plus or percent")
            val max = (o["maxResults"] as? JsonPrimitive)?.intOrNull ?: 50
            if (max !in 1..50) bad("search.maxResults", "must be 1..50")
            val f = o["fields"] as? JsonObject ?: bad("search.fields", "must be an object")
            val known = setOf("id", "title", "author", "description", "cover", "series", "tags", "sizeBytes", "language", "uploadDate", "seeders")
            f.keys.firstOrNull { it !in known }?.let { bad("search.fields", "has unknown field '$it'; allowed: ${known.sorted().joinToString()}") }
            fun spec(k: String) = f[k]?.let { HtmlFieldSpec.parse(it, "search.fields.$k") }
            return HtmlSearchConfig(
                urlTemplate = template,
                lowercaseQuery = o.bool("lowercaseQuery") ?: false,
                plusEncoding = enc == "plus",
                recognize = o.str("recognize")?.let { HtmlSelector.compile(it, "search.recognize") },
                loginRequired = o.str("loginRequired")?.let { HtmlSelector.compile(it, "search.loginRequired") },
                item = HtmlSelector.compile(o.req("item"), "search.item"),
                maxResults = max,
                id = spec("id") ?: bad("search.fields", "must map id"),
                title = spec("title") ?: bad("search.fields", "must map title"),
                author = spec("author"), description = spec("description"), cover = spec("cover"),
                series = spec("series"), tags = spec("tags"), sizeBytes = spec("sizeBytes"),
                language = spec("language"), uploadDate = spec("uploadDate"), seeders = spec("seeders"),
            )
        }

        private fun parseDetail(o: JsonObject): HtmlDetailConfig {
            val t = o["table"] as? JsonObject ?: bad("detail.table", "must be an object")
            val labels = (o.strings("infoHashLabels", "detail.infoHashLabels", 6, 60) ?: bad("detail.infoHashLabels", "must be an array"))
            val trackers = o.strings("trackerLabels", "detail.trackerLabels", 6, 60).orEmpty()
            if (labels.isEmpty()) bad("detail.infoHashLabels", "must not be empty")
            val schemes = o.strings("trackerSchemes", "detail.trackerSchemes", 4, 10) ?: listOf("http", "https", "udp")
            schemes.firstOrNull { it !in setOf("http", "https", "udp") }?.let { bad("detail.trackerSchemes", "has unsupported scheme '$it'") }
            val maxTr = (o["maxTrackers"] as? JsonPrimitive)?.intOrNull ?: 12
            if (maxTr !in 0..30) bad("detail.maxTrackers", "must be 0..30")
            return HtmlDetailConfig(
                recognize = HtmlSelector.compile(o.req("recognize"), "detail.recognize"),
                loginRequired = o.str("loginRequired")?.let { HtmlSelector.compile(it, "detail.loginRequired") },
                title = HtmlFieldSpec.parse(o["title"] ?: bad("detail.title", "is required"), "detail.title"),
                magnet = o.str("magnet")?.let { HtmlSelector.compile(it, "detail.magnet") },
                table = HtmlTableConfig(
                    HtmlSelector.compile(t.req("rows"), "detail.table.rows"),
                    HtmlSelector.compile(t.req("label"), "detail.table.label"),
                    HtmlSelector.compile(t.req("value"), "detail.table.value"),
                ),
                infoHashLabels = labels.map { it.lowercase() }.toSet(),
                trackerLabels = trackers.map { it.lowercase() }.toSet(),
                trackerSchemes = schemes.toSet(),
                maxTrackers = maxTr,
            )
        }

        private fun parseAuth(o: JsonObject, hosts: Set<String>, base: HttpUrl): HtmlAuthConfig {
            if (o.str("type") != AUTH_FORM) bad("authentication.type", "must be \"$AUTH_FORM\"")
            val cookieHosts = o.strings("cookieHosts", "authentication.cookieHosts", 4, 253) ?: bad("authentication.cookieHosts", "must be an array")
            if (cookieHosts.isEmpty()) bad("authentication.cookieHosts", "must not be empty")
            cookieHosts.firstOrNull { it !in hosts }?.let { bad("authentication.cookieHosts", "host '$it' is not a declared domain") }
            val ch = cookieHosts.toSet()
            fun httpsOn(key: String, src: JsonObject): HttpUrl {
                val u = UrlPolicy.requireAllowedHttps(src.req(key), hosts, "authentication.$key")
                if (u.host !in ch) bad("authentication.$key", "host '${u.host}' must be one of cookieHosts")
                return u
            }
            val form = o["form"] as? JsonObject ?: bad("authentication.form", "must be an object")
            val v = o["verify"] as? JsonObject ?: bad("authentication.verify", "must be an object")
            val verifyUrl = httpsOn("url", v)
            val hints = v.strings("loginHints", "authentication.verify.loginHints", 6, 80) ?: bad("authentication.verify.loginHints", "must be an array")
            if (hints.isEmpty()) bad("authentication.verify.loginHints", "must not be empty")
            val rules = (v["authenticated"] as? JsonArray)?.mapIndexed { i, r -> parseRule(r, "authentication.verify.authenticated[$i]", 0) }
                ?: bad("authentication.verify.authenticated", "must be an array")
            if (rules.isEmpty() || rules.size > 6) bad("authentication.verify.authenticated", "needs 1..6 rules")
            val loginForms = v.strings("loginForms", "authentication.verify.loginForms", 4, HtmlSelector.MAX_LENGTH).orEmpty()
                .map { HtmlSelector.compile(it, "authentication.verify.loginForms") }
            val challenge = o["challenge"] as? JsonObject
            val recheck = (o["recheckSeconds"] as? JsonPrimitive)?.intOrNull ?: 300
            if (recheck !in 30..3600) bad("authentication.recheckSeconds", "must be 30..3600")
            return HtmlAuthConfig(
                loginUrl = httpsOn("loginUrl", o),
                cookieHosts = ch,
                form = HtmlSelector.compile(form.str("selector") ?: "form:has(input[type=password])", "authentication.form.selector"),
                username = HtmlSelector.compile(form.req("username"), "authentication.form.username"),
                password = HtmlSelector.compile(form.str("password") ?: "input[type=password][name]", "authentication.form.password"),
                hidden = HtmlSelector.compile(form.str("hidden") ?: "input[type=hidden][name]", "authentication.form.hidden"),
                imageSubmit = form.str("imageSubmit")?.let { HtmlSelector.compile(it, "authentication.form.imageSubmit") },
                challengeMarkers = challenge?.strings("markers", "authentication.challenge.markers", 8, 40).orEmpty().map { it.lowercase() },
                challengeNotice = challenge?.str("noticeSelector")?.let { HtmlSelector.compile(it, "authentication.challenge.noticeSelector") },
                challengeWords = challenge?.strings("noticeWords", "authentication.challenge.noticeWords", 8, 40).orEmpty().map { it.lowercase() },
                verify = HtmlVerifyConfig(
                    url = verifyUrl,
                    authenticated = rules,
                    loginHints = hints.map { it.lowercase() },
                    loginForms = loginForms,
                    passwordForm = HtmlSelector.compile(v.str("passwordForm") ?: "form:has(input[type=password])", "authentication.verify.passwordForm"),
                ),
                logoutLink = (o["logout"] as? JsonObject)?.str("linkSelector")?.let { HtmlSelector.compile(it, "authentication.logout.linkSelector") },
                recheckSeconds = recheck,
            )
        }

        private fun parseRule(e: kotlinx.serialization.json.JsonElement, what: String, depth: Int): HtmlRule {
            if (depth > 1) bad(what, "is nested too deeply")
            val o = e as? JsonObject ?: bad(what, "must be an object")
            return when {
                "selector" in o -> {
                    val min = (o["minCount"] as? JsonPrimitive)?.intOrNull ?: 1
                    if (min !in 1..20) bad(what, "minCount must be 1..20")
                    HtmlRule.Selector(HtmlSelector.compile(o.req("selector"), "$what.selector"), min)
                }
                "textAny" in o -> {
                    val words = o.strings("textAny", "$what.textAny", 16, 40)!!.map { it.lowercase() }
                    val min = (o["minMatches"] as? JsonPrimitive)?.intOrNull ?: 1
                    if (words.isEmpty() || min !in 1..words.size) bad(what, "minMatches must be 1..${words.size}")
                    HtmlRule.TextAny(words, min)
                }
                "all" in o -> {
                    val rules = (o["all"] as? JsonArray)?.mapIndexed { i, r -> parseRule(r, "$what.all[$i]", depth + 1) } ?: bad(what, "all must be an array")
                    if (rules.isEmpty() || rules.size > 4) bad(what, "all needs 1..4 rules")
                    HtmlRule.All(rules)
                }
                else -> bad(what, "needs selector, textAny or all")
            }
        }

        private fun JsonObject.req(key: String): String = str(key)?.trim()?.takeIf { it.isNotEmpty() } ?: bad(key, "is required and must be a string")
    }
}
