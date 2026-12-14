package app.mybooks.sources.plugins.html

import app.mybooks.sources.AcquisitionPlan
import app.mybooks.sources.AcquisitionPlanner
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.BrowseTopic
import app.mybooks.sources.CatalogSource
import app.mybooks.sources.SourceException
import app.mybooks.sources.TransferItem
import app.mybooks.sources.UrlPolicy
import app.mybooks.sources.auth.SecretStore
import app.mybooks.sources.normalizeQuery
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.net.URLEncoder
import java.util.Locale

/** Why a sign-in did not produce a verified session. Messages are user-presentable and never contain secrets. */
class HtmlLoginException(
    val reason: Reason,
    message: String,
    cause: Throwable? = null,
    /** Flags/counts/path of the protected-page check (no cookies, credentials, query or HTML); null if none ran. */
    val diagnostics: String? = null,
) : Exception(message, cause) {
    enum class Reason {
        /** Blank username/password. */
        INVALID_INPUT,

        /** The site rejected the username/password. */
        INVALID_CREDENTIALS,

        /** The site asks for a CAPTCHA / human check this app cannot show. */
        CHALLENGE_REQUIRED,

        /** The POST looked accepted but the protected page did not show a signed-in session. */
        NOT_VERIFIED,

        /** The login page no longer has the expected form (or posts somewhere unsupported). */
        FORM_CHANGED,
    }
}

/**
 * Runtime of a `declarative-html` source package: searches a server-rendered HTML site, resolves a detail page to a torrent
 * [AcquisitionPlan], and (when the package declares `account.sign-in`) signs in through the site's own HTML form.
 *
 * Never downloads anything; the core owns the torrent. The password is used for one POST and dropped. Only a session that an
 * independent protected-page request confirmed is persisted, under `"<id>.session"` in [secretStore].
 * Nothing here logs requests, responses, cookies or credentials.
 */
class HtmlCatalogSource(
    private val pkg: HtmlSourcePackage,
    secretStore: SecretStore,
    client: HtmlHttpClient = OkHttpHtmlClient(),
    private val clock: () -> Long = System::currentTimeMillis,
) : CatalogSource, app.mybooks.sources.CatalogDetailSource {
    constructor(pkg: HtmlSourcePackage, secretStore: SecretStore, okHttp: OkHttpClient) :
        this(pkg, secretStore, OkHttpHtmlClient(okHttp))

    override val info = pkg.info
    override val permissions = pkg.permissions

    private val auth = pkg.auth
    // Preview and replacement checks inspect only info/permissions. Restoring a session can
    // migrate or discard stored cookies, so defer it until the installed source is used.
    private val session by lazy {
        HtmlSession(pkg.hosts, auth?.cookieHosts.orEmpty(), auth?.secretKey(pkg.id), secretStore.takeIf { auth != null }, client, clock = clock)
    }
    private val loginLock = Mutex()
    @Volatile private var lastCheckedAt = 0L

    /** Safe (no personal data) description of the most recent protected-page check, or null if none ran this process. */
    @Volatile var lastVerificationSummary: String? = null
        private set

    /** True only after a login that was verified against the site; restored from the secret store. */
    fun isAuthenticated(): Boolean = auth != null && session.isVerified

    override suspend fun search(query: String): List<CatalogBook> {
        val cfg = pkg.search
        var q = normalizeQuery(query)
        if (cfg.lowercaseQuery) q = q.lowercase(Locale.ROOT)
        val encoded = if (cfg.plusEncoding) URLEncoder.encode(q, "UTF-8") else UrlPolicy.encodeQuery(q)
        val url = UrlPolicy.requireAllowedHttps(cfg.urlTemplate.replace(UrlPolicy.QUERY_PLACEHOLDER, encoded), pkg.hosts, "search url")
        ensureSession()
        val page = session.get(url)
        val doc = HtmlContentParser.parseDocument(page.body, page.url)
        if (HtmlContentParser.requiresLogin(cfg.loginRequired, doc)) throw SourceException.AuthRequired(page.status)
        if (!HtmlContentParser.looksLikeListing(pkg, doc)) throw SourceException.SourceChanged("unrecognized search page")
        return HtmlContentParser.parseSearch(pkg, doc, page.url, page.privileged)
    }

    private var topicCache: List<BrowseTopic>? = null

    override suspend fun topics(): List<BrowseTopic> {
        // The native adapter is deliberately scoped to ABB; arbitrary HTML packages retain search-only behavior.
        if (pkg.id != "audiobookbay") return emptyList()
        topicCache?.let { return it }
        val page = session.get(pkg.baseUrl.resolve("/audio-books/tag/fantasy/")!!)
        val doc = HtmlContentParser.parseDocument(page.body, page.url)
        val found = parseTopics(doc, pkg.id, pkg.baseUrl)
        // Listings omit keyword links. Read a bounded sample of actual detail links to retain their exact tag paths.
        val details = HtmlContentParser.parseSearch(pkg, doc, page.url, page.privileged).take(3)
        val extra = details.flatMap { book ->
            try {
                val detail = session.get(pkg.baseUrl.resolve(book.id)!!)
                parseTopics(HtmlContentParser.parseDocument(detail.body, detail.url), pkg.id, pkg.baseUrl)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { emptyList() }
        }
        return (extra + found).distinctBy { it.id }.also { topicCache = it }
    }

    override suspend fun browseTopic(topic: BrowseTopic): List<CatalogBook> {
        require(pkg.id == "audiobookbay" && topic.sourceId == pkg.id && TOPIC_PATH.matches(topic.id)) { "Invalid ABB topic" }
        val url = UrlPolicy.requireAllowedHttps(pkg.baseUrl.resolve(topic.id)!!.toString(), pkg.hosts, "topic URL")
        ensureSession()
        val page = session.get(url)
        val doc = HtmlContentParser.parseDocument(page.body, page.url)
        if (HtmlContentParser.requiresLogin(pkg.search.loginRequired, doc)) throw SourceException.AuthRequired(page.status)
        if (!HtmlContentParser.looksLikeListing(pkg, doc)) throw SourceException.SourceChanged("unrecognized topic page")
        return HtmlContentParser.parseSearch(pkg, doc, page.url, page.privileged)
    }

    companion object {
        private val TOPIC_PATH = Regex("/audio-books/(tag|type)/[a-z0-9][a-z0-9-]{0,100}/")
        internal fun parseTopics(doc: org.jsoup.nodes.Document, sourceId: String, base: okhttp3.HttpUrl): List<BrowseTopic> {
            val links = doc.select("a[href], link[rel=canonical][href]")
            return links.mapNotNull { link ->
                val url = base.resolve(link.attr("href")) ?: return@mapNotNull null
                if (url.host != base.host || url.query != null || !TOPIC_PATH.matches(url.encodedPath)) return@mapNotNull null
                val label = link.text().trim().ifEmpty { doc.selectFirst("h1.archiveTitle")?.text()?.removePrefix("Free ")?.removeSuffix(" Audiobooks Download")?.trim().orEmpty() }
                if (label.isEmpty()) return@mapNotNull null
                BrowseTopic(sourceId, url.encodedPath, label.take(80), kind = if ("/type/" in url.encodedPath) "category" else "tag")
            }.distinctBy { it.id }.take(200)
        }
    }

    override suspend fun detail(book: CatalogBook): CatalogBook {
        if (pkg.id != "audiobookbay" || book.sourceId != pkg.id || !pkg.isBookId(book.id)) return book
        ensureSession()
        val page = session.get(pkg.baseUrl.resolve(book.id)!!)
        val doc = HtmlContentParser.parseDocument(page.body, page.url)
        return book.copy(abbEvidence = parseAbbRecordingEvidence(book, doc))
    }

    /**
     * Fetches the book's detail page and returns a torrent plan built from the page's explicit magnet / info hash (plus its tracker
     * rows). Direct-download and other links on the page are advertisements and are never read.
     */
    suspend fun resolve(book: CatalogBook): AcquisitionPlan {
        val detailCfg = pkg.detail ?: return AcquisitionPlan.Unavailable("${pkg.name} cannot resolve books", retryable = false)
        if (book.sourceId != pkg.id || !pkg.isBookId(book.id)) {
            return AcquisitionPlan.Unavailable("This is not a ${pkg.name} book", retryable = false)
        }
        ensureSession()
        val page = session.get(pkg.baseUrl.resolve(book.id)!!)
        val doc = HtmlContentParser.parseDocument(page.body, page.url)
        val detail = HtmlContentParser.parseDetail(pkg, doc)
        if (detail == null) {
            if (HtmlContentParser.requiresLogin(detailCfg.loginRequired, doc)) throw SourceException.AuthRequired(page.status)
            throw SourceException.SourceChanged("unrecognized detail page")
        }
        val hash = detail.infoHash
        val magnet = detail.magnet
        if (hash == null || magnet == null) {
            val hint = if (auth != null && !isAuthenticated()) " Signing in to ${pkg.name} may reveal it." else ""
            return AcquisitionPlan.Unavailable("${pkg.name} lists no torrent info hash for this book.$hint", retryable = false)
        }
        // Final gate shared with every other source: a torrent reference must be a magnet whose btih parses.
        val (ref, kind) = AcquisitionPlanner.validateReference(magnet, "torrent", emptySet())
            ?: return AcquisitionPlan.Unavailable("${pkg.name} offered an unusable magnet for this book", retryable = false)
        if (kind != "torrent") return AcquisitionPlan.Unavailable("${pkg.name} offered an unusable magnet for this book", retryable = false)
        return AcquisitionPlan.Ready(
            items = listOf(TransferItem.Torrent(info.id, hash, magnetUri = ref)),
            locator = "${info.id}:${book.id}",
        )
    }

    /**
     * Signs in with the site's native form. Success means an independent GET of the protected page shows positive signed-in evidence;
     * only then are the cookies persisted. A failed or unverified attempt leaves no session behind.
     */
    suspend fun login(username: String, password: String) {
        val cfg = auth ?: throw SourceException.Unsupported(info.id, "sign-in")
        loginLock.withLock {
            val user = username.trim()
            if (user.isEmpty() || password.isEmpty()) {
                throw HtmlLoginException(HtmlLoginException.Reason.INVALID_INPUT, "Enter your ${pkg.name} username and password")
            }
            session.clear() // a fresh login must not reuse an old session
            try {
                val loginPage = session.get(cfg.loginUrl)
                val loginDoc = HtmlContentParser.parseDocument(loginPage.body, loginPage.url)
                val form = HtmlAuthParser.parseLoginForm(cfg, loginDoc, loginPage.url)
                    ?: throw HtmlLoginException(HtmlLoginException.Reason.FORM_CHANGED, "${pkg.name}'s login page changed; sign-in is unavailable until the source is updated")
                if (form.challenge) throw challenge()

                val fields = ArrayList<Pair<String, String>>()
                fields += form.hidden
                fields += form.usernameField to user
                fields += form.passwordField to password
                form.imageButton?.let { fields += "$it.x" to "1"; fields += "$it.y" to "1" }
                val result = session.post(form.action, fields)
                val resultDoc = HtmlContentParser.parseDocument(result.body, result.url)
                if (HtmlAuthParser.isChallenge(cfg, resultDoc)) throw challenge()
                if (HtmlAuthParser.verify(cfg, resultDoc, result.url, result.status).loginForm) {
                    throw HtmlLoginException(HtmlLoginException.Reason.INVALID_CREDENTIALS, "${pkg.name} rejected the username or password")
                }
                // Verify with an independent request to a protected page rather than trusting the POST reply.
                val check = checkProtected()
                if (check.state != HtmlSessionState.AUTHENTICATED) {
                    throw HtmlLoginException(
                        HtmlLoginException.Reason.NOT_VERIFIED,
                        "Sign-in could not be verified: ${pkg.name}'s member area did not show a signed-in session (${check.summary}). Check your credentials or try again later",
                        diagnostics = check.summary,
                    )
                }
                lastCheckedAt = clock()
                session.commitVerified()
            } catch (e: SourceException.AuthRequired) {
                session.clear()
                throw HtmlLoginException(HtmlLoginException.Reason.INVALID_CREDENTIALS, "${pkg.name} refused the sign-in (HTTP ${e.httpStatus})", e)
            } catch (e: Throwable) {
                session.clear()
                throw e
            }
        }
    }

    /** Best-effort server logout, then always forgets the session locally. */
    suspend fun logout() {
        val cfg = auth ?: return
        loginLock.withLock {
            try {
                if (session.isVerified) {
                    val page = session.get(cfg.verify.url)
                    HtmlAuthParser.logoutUrl(cfg, HtmlContentParser.parseDocument(page.body, page.url), page.url)?.let { session.get(it) }
                }
            } catch (_: Exception) {
                // Local sign-out must succeed even offline.
            } finally {
                session.clear()
            }
        }
    }

    private fun challenge() = HtmlLoginException(
        HtmlLoginException.Reason.CHALLENGE_REQUIRED,
        "${pkg.name} is asking for a CAPTCHA / human check, which this app can't show. Sign in on ${pkg.baseUrl.host} in a browser, then try again later",
    )

    /** GETs the protected page with the current session and classifies it. 401/403 means anonymous. */
    private suspend fun checkProtected(): HtmlVerification {
        val cfg = auth!!
        val check = try {
            val page = session.get(cfg.verify.url)
            HtmlAuthParser.verify(cfg, HtmlContentParser.parseDocument(page.body, page.url), page.url, page.status)
        } catch (e: SourceException.AuthRequired) {
            HtmlVerification.denied(e.httpStatus, cfg.verify.url.encodedPath)
        }
        lastVerificationSummary = check.summary
        return check
    }

    /**
     * A stored session is verified against the protected page before use (at most every `recheckSeconds`); one the site no longer
     * honours is dropped so the UI stops claiming sign-in. Transient failures keep the session, and an inconclusive page never
     * signs the user out.
     */
    private suspend fun ensureSession() {
        val cfg = auth ?: return
        if (!session.isVerified) return
        val now = clock()
        if (lastCheckedAt != 0L && now - lastCheckedAt < cfg.recheckSeconds * 1000L) return
        loginLock.withLock {
            if (!session.isVerified) return
            val check = try { checkProtected() } catch (_: SourceException) { return }
            lastCheckedAt = clock()
            if (check.state == HtmlSessionState.ANONYMOUS) session.clear()
        }
    }
}
