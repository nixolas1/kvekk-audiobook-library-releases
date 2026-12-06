package app.mybooks.sources.plugins.html

import app.mybooks.sources.AcquisitionPlanner
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.TextSanitizer
import app.mybooks.sources.UrlPolicy
import app.mybooks.sources.plugins.Values
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal class HtmlDetail(val title: String, val infoHash: String?, val magnet: String?)

/** Pure HTML → data for the search and detail pages of a plugin. No I/O. */
internal object HtmlContentParser {
    private val hex40 = Regex("^[0-9a-fA-F]{40}$")
    private const val MAX_TAGS = 12

    fun parseDocument(html: String, pageUrl: HttpUrl): Document = Jsoup.parse(html, pageUrl.toString())

    /** True when the page is the site's listing layout (results *or* its "nothing found" notice). */
    fun looksLikeListing(pkg: HtmlSourcePackage, doc: Document): Boolean = pkg.search.recognize?.matches(doc) ?: true

    fun requiresLogin(selector: HtmlSelector?, doc: Document): Boolean = selector?.matches(doc) == true

    fun parseSearch(pkg: HtmlSourcePackage, doc: Document, pageUrl: HttpUrl): List<CatalogBook> {
        val cfg = pkg.search
        val out = ArrayList<CatalogBook>()
        val seen = HashSet<String>()
        for (item in cfg.item.select(doc).take(HtmlFieldSpec.MAX_MATCHES)) {
            if (out.size >= cfg.maxResults) break
            val id = cfg.id.first(item)?.let { pkg.bookId(it, pageUrl) } ?: continue
            if (!seen.add(id)) continue
            val title = TextSanitizer.line(cfg.title.first(item), 200)
            if (title.isEmpty()) continue
            out += CatalogBook(
                sourceId = pkg.id,
                id = id,
                sourceUrl = pkg.baseUrl.resolve(id)?.toString(),
                language = cfg.language?.first(item)?.let { TextSanitizer.line(it, 80) }?.ifEmpty { null },
                uploadDate = uploadDate(cfg.uploadDate?.first(item)),
                seeders = Values.seeders(cfg.seeders?.first(item)),
                title = title,
                author = TextSanitizer.line(cfg.author?.values(item)?.joinToString(", "), 120),
                description = TextSanitizer.line(cfg.description?.first(item), 300),
                coverUrl = cfg.cover?.first(item)?.let { coverUrl(pkg, it, pageUrl) },
                series = cfg.series?.first(item)?.let { TextSanitizer.line(it, 200) }?.ifEmpty { null },
                tags = cfg.tags?.values(item).orEmpty().map { TextSanitizer.line(it, 40) }.filter { it.isNotEmpty() }.distinct().take(MAX_TAGS),
                sizeBytes = cfg.sizeBytes?.first(item)?.toLongOrNull()?.coerceAtLeast(0) ?: 0,
            )
        }
        return out
    }

    /** Supported source date shapes only; strict resolution rejects impossible dates. */
    private fun uploadDate(raw: String?): String? {
        val value = raw?.trim() ?: return null
        Values.isoDate(value)?.let { return it }
        val format = java.time.format.DateTimeFormatter.ofPattern("d MMM uuuu", java.util.Locale.ENGLISH)
            .withResolverStyle(java.time.format.ResolverStyle.STRICT)
        return runCatching { java.time.LocalDate.parse(value, format).toString() }.getOrNull()
    }

    private fun coverUrl(pkg: HtmlSourcePackage, raw: String, pageUrl: HttpUrl): String? {
        val url = pageUrl.resolve(raw.trim()) ?: return null
        return try {
            when (pkg.coverPolicy) {
                CoverPolicy.DECLARED -> UrlPolicy.requireAllowedHttps(url.toString(), pkg.hosts, "cover")
                CoverPolicy.ANY_HTTPS -> UrlPolicy.requireHttps(url.toString(), "cover")
            }.toString()
        } catch (_: app.mybooks.sources.SourceException.InvalidPackage) {
            null
        }
    }

    /** Detail page → title, explicit info hash and (if the page has one) an explicit magnet. Null if the page is not a detail page. */
    fun parseDetail(pkg: HtmlSourcePackage, doc: Document): HtmlDetail? {
        val cfg = pkg.detail ?: return null
        if (!cfg.recognize.matches(doc)) return null
        val title = TextSanitizer.line(cfg.title.first(doc), 300)
        if (title.isEmpty()) return null
        var hash: String? = null
        val trackers = LinkedHashSet<String>()
        // Tracker/file rows can precede the hash. The response is already size-bounded;
        // scan every row while bounding the tracker values retained for the magnet.
        for (row in cfg.table.rows.select(doc)) {
            val label = cfg.table.label.first(row)?.text()?.trim()?.removeSuffix(":")?.trim()?.lowercase() ?: continue
            when {
                label in cfg.infoHashLabels && hash == null -> {
                    val value = cfg.table.value.first(row)?.text()?.trim() ?: continue
                    if (hex40.matches(value)) hash = value.lowercase()
                }
                label in cfg.trackerLabels && trackers.size < cfg.maxTrackers -> {
                    val value = cfg.table.value.first(row)?.text()?.trim() ?: continue
                    trackerOrNull(value, cfg.trackerSchemes)?.let { trackers += it }
                }
            }
        }
        val explicitMagnet = cfg.magnet?.select(doc)?.map { it.attr("href").trim() }
            ?.firstOrNull { it.startsWith("magnet:", ignoreCase = true) && AcquisitionPlanner.magnetInfoHash(it) != null }
        val magnetHash = explicitMagnet?.let { AcquisitionPlanner.magnetInfoHash(it) }
        // The page's own magnet wins, but its hash must agree with the table when both exist.
        if (hash != null && magnetHash != null && !magnetHash.equals(hash, ignoreCase = true)) return HtmlDetail(title, null, null)
        val finalHash = hash ?: magnetHash
        val magnet = explicitMagnet ?: hash?.let { buildMagnet(it, title, trackers.take(cfg.maxTrackers)) }
        // Validate the hash of whatever we are about to offer; a magnet that does not parse back to the hash is dropped.
        if (magnet != null && !AcquisitionPlanner.magnetInfoHash(magnet).equals(finalHash, ignoreCase = true)) return HtmlDetail(title, null, null)
        return HtmlDetail(title, finalHash, magnet)
    }

    fun buildMagnet(hash: String, title: String, trackers: List<String>): String {
        val sb = StringBuilder("magnet:?xt=urn:btih:").append(hash.lowercase())
        sb.append("&dn=").append(UrlPolicy.encodeQuery(title.take(120)))
        for (t in trackers) sb.append("&tr=").append(UrlPolicy.encodeQuery(t))
        return sb.toString()
    }

    private fun trackerOrNull(raw: String, schemes: Set<String>): String? {
        if (raw.length > 200 || raw.any { it.isWhitespace() || it.isISOControl() }) return null
        val scheme = raw.substringBefore("://", "").lowercase()
        if (scheme !in schemes) return null
        val url = raw.replaceFirst(scheme, "http", ignoreCase = true).toHttpUrlOrNull() ?: return null
        return if (url.host.isNotEmpty()) raw else null
    }
}

internal class HtmlLoginForm(
    val action: HttpUrl,
    val usernameField: String,
    val passwordField: String,
    /** Hidden inputs (nonces, redirect targets, …) echoed back verbatim. */
    val hidden: List<Pair<String, String>>,
    /** Name of an `<input type=image>` submit button, whose `.x`/`.y` coordinates browsers send; null when unnamed. */
    val imageButton: String?,
    val challenge: Boolean,
)

enum class HtmlSessionState { AUTHENTICATED, ANONYMOUS, UNKNOWN }

/** Flags, counts and the response *path* of a protected-page check — no query, cookies, text or HTML, so [summary] is safe to log. */
internal class HtmlVerification(
    val state: HtmlSessionState,
    val path: String,
    val status: Int,
    val passwordForm: Boolean,
    val loginForm: Boolean,
    val metaRefresh: Boolean,
    val loginRedirect: Boolean,
    val authenticatedRules: Int,
) {
    val summary: String
        get() = "protected page ${state.name.lowercase()}: HTTP $status at $path; loginForm=${yn(loginForm)} passwordForm=${yn(passwordForm)} " +
            "metaRefresh=${yn(metaRefresh)} loginRedirect=${yn(loginRedirect)} signedInEvidence=$authenticatedRules"

    private fun yn(b: Boolean) = if (b) "yes" else "no"

    companion object {
        /** The site answered 401/403 for the protected page. */
        fun denied(status: Int, path: String) = HtmlVerification(HtmlSessionState.ANONYMOUS, path, status, false, false, false, true, 0)
    }
}

/** Login form discovery and protected-page classification, driven entirely by [HtmlAuthConfig]. */
internal object HtmlAuthParser {
    private val refreshUrl = Regex("url\\s*=\\s*['\"]?([^'\";\\s]+)", RegexOption.IGNORE_CASE)
    private const val MAX_SCRIPTS = 20
    private const val MAX_SCRIPT_CHARS = 50_000

    /** Null if no password form is present, no username field exists, or the action is not an https cookie host. */
    fun parseLoginForm(cfg: HtmlAuthConfig, doc: Document, pageUrl: HttpUrl): HtmlLoginForm? {
        val form = cfg.form.select(doc).firstOrNull { cfg.password.matches(it) } ?: return null
        val password = cfg.password.first(form)?.attr("name")?.takeIf { it.isNotEmpty() } ?: return null
        val user = cfg.username.first(form)?.attr("name")?.takeIf { it.isNotEmpty() } ?: return null
        val action = form.attr("action").ifBlank { pageUrl.toString() }
        val actionUrl = pageUrl.resolve(action)?.takeIf { it.isHttps && it.port == 443 && it.host in cfg.cookieHosts && it.username.isEmpty() && it.password.isEmpty() } ?: return null
        val hidden = cfg.hidden.select(form).map { it.attr("name") to it.attr("value") }
        val image = cfg.imageSubmit?.first(form)?.attr("name")?.takeIf { it.isNotEmpty() }
        return HtmlLoginForm(actionUrl, user, password, hidden, image, hasChallenge(cfg, doc, form))
    }

    private fun hasChallenge(cfg: HtmlAuthConfig, doc: Document, scope: Element): Boolean {
        if (cfg.challengeMarkers.isEmpty()) return false
        val html = scope.outerHtml().lowercase()
        if (cfg.challengeMarkers.any { it in html }) return true
        return doc.select("script[src], iframe[src]").any { e -> cfg.challengeMarkers.any { it in e.attr("src").lowercase() } }
    }

    /** True when the page demands a CAPTCHA / human check instead of (or in addition to) credentials. */
    fun isChallenge(cfg: HtmlAuthConfig, doc: Document): Boolean {
        if (hasChallenge(cfg, doc, doc.body())) return true
        val notice = cfg.challengeNotice ?: return false
        val text = notice.select(doc).joinToString(" ") { it.text() }.lowercase()
        return cfg.challengeWords.any { it in text }
    }

    /**
     * Classifies the response of a *protected* member endpoint. A redirect to a login page (HTTP, meta refresh, inline script),
     * or a login form, means anonymous. Signed-in needs positive evidence from a configured rule; absence of login evidence alone
     * is never success.
     */
    fun verify(cfg: HtmlAuthConfig, doc: Document, pageUrl: HttpUrl, status: Int): HtmlVerification {
        val v = cfg.verify
        val refreshes = doc.select("meta[http-equiv=refresh]").map { it.attr("content") }
        val targets = refreshes.mapNotNull { refreshUrl.find(it)?.groupValues?.get(1)?.lowercase() }
        val metaToLogin = targets.any { t -> v.loginHints.any { it in t } }
        val jsToLogin = doc.select("script:not([src])").take(MAX_SCRIPTS).any { s ->
            val data = s.data().take(MAX_SCRIPT_CHARS).lowercase()
            v.loginHints.any { h -> scriptRedirectsTo(data, h) }
        }
        val onLoginPage = v.loginHints.any { it in pageUrl.encodedPath.lowercase() }
        val passwordForms = v.passwordForm.select(doc)
        val loginForm = v.loginForms.any { it.matches(doc) } ||
            passwordForms.any { f -> v.loginHints.any { it in f.attr("action").lowercase() } }
        val evidence = v.authenticated.count { evaluate(it, doc) }
        val loginRedirect = metaToLogin || jsToLogin || onLoginPage
        val state = when {
            loginRedirect || loginForm -> HtmlSessionState.ANONYMOUS
            evidence > 0 -> HtmlSessionState.AUTHENTICATED
            passwordForms.isNotEmpty() -> HtmlSessionState.ANONYMOUS
            else -> HtmlSessionState.UNKNOWN
        }
        return HtmlVerification(state, pageUrl.encodedPath, status, passwordForms.isNotEmpty(), loginForm, refreshes.isNotEmpty(), loginRedirect, evidence)
    }

    /** `location = '…hint'`, `location.href = "…hint"`, `location.replace('…hint')` — a static shape, no site-supplied pattern. */
    private fun scriptRedirectsTo(script: String, hint: String): Boolean {
        var from = 0
        while (true) {
            val at = script.indexOf("location", from)
            if (at < 0) return false
            from = at + 8
            var i = from
            for (suffix in listOf(".href", ".replace", ".assign")) if (script.startsWith(suffix, i)) { i += suffix.length; break }
            while (i < script.length && script[i].isWhitespace()) i++
            if (i >= script.length || (script[i] != '=' && script[i] != '(')) continue
            i++
            while (i < script.length && script[i].isWhitespace()) i++
            if (i >= script.length || (script[i] != '\'' && script[i] != '"')) continue
            val quote = script[i]
            val end = script.indexOf(quote, i + 1)
            if (end > 0 && script.substring(i + 1, end).contains(hint)) return true
        }
    }

    private fun evaluate(rule: HtmlRule, doc: Document): Boolean = when (rule) {
        is HtmlRule.Selector -> rule.selector.select(doc).size >= rule.minCount
        is HtmlRule.TextAny -> {
            val text = doc.body().text().lowercase()
            rule.words.count { containsWord(text, it) } >= rule.minMatches
        }
        is HtmlRule.All -> rule.rules.all { evaluate(it, doc) }
    }

    private fun containsWord(text: String, word: String): Boolean {
        var from = 0
        while (true) {
            val i = text.indexOf(word, from)
            if (i < 0) return false
            val before = i == 0 || !text[i - 1].isLetterOrDigit()
            val after = i + word.length >= text.length || !text[i + word.length].isLetterOrDigit()
            if (before && after) return true
            from = i + 1
        }
    }

    /** First logout link on a signed-in page, if it stays on a cookie host. */
    fun logoutUrl(cfg: HtmlAuthConfig, doc: Document, pageUrl: HttpUrl): HttpUrl? =
        cfg.logoutLink?.select(doc)?.firstOrNull { it.hasAttr("href") }?.let { pageUrl.resolve(it.attr("href")) }
            ?.takeIf { it.isHttps && it.host in cfg.cookieHosts }
}
