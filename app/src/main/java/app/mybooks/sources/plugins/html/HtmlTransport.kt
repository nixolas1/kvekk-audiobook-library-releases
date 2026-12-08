package app.mybooks.sources.plugins.html

import app.mybooks.sources.SourceException
import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * One HTTP exchange, made by the runtime and executed by an [HtmlHttpClient]. The client must not follow redirects, keep
 * cookies, add credentials or log anything: the runtime owns all of that. [form] is sent as `application/x-www-form-urlencoded`.
 */
class HtmlRequest(val url: HttpUrl, val headers: Map<String, String>, val form: List<Pair<String, String>>? = null) {
    val isPost get() = form != null
    override fun toString() = "HtmlRequest(${if (isPost) "POST" else "GET"} ${url.scheme}://${url.host}${url.encodedPath})" // never form/cookies
}

/** [location] is the raw `Location` header of a redirect; [setCookies] the raw `Set-Cookie` values. */
class HtmlResponse(
    val status: Int,
    val body: String = "",
    val location: String? = null,
    val setCookies: List<String> = emptyList(),
    val retryAfterSeconds: Int? = null,
)

/** Minimal transport seam so plugins are testable without a network. */
fun interface HtmlHttpClient {
    suspend fun execute(request: HtmlRequest): HtmlResponse
}

/** [HtmlHttpClient] over OkHttp with redirects, cookies and authenticators switched off and a bounded body. */
class OkHttpHtmlClient(client: OkHttpClient = OkHttpClient(), private val maxBytes: Long = MAX_BYTES) : HtmlHttpClient {
    private val http: OkHttpClient = client.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    override suspend fun execute(request: HtmlRequest): HtmlResponse {
        val b = Request.Builder().url(request.url)
        request.headers.forEach { (k, v) -> b.header(k, v) }
        request.form?.let { f -> b.post(FormBody.Builder().apply { f.forEach { (k, v) -> add(k, v) } }.build()) } ?: b.get()
        return suspendCancellableCoroutine { cont ->
            val call = http.newCall(b.build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    cont.resumeWithException(SourceException.Network(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    val out = try {
                        response.use { Result.success(read(it)) }
                    } catch (e: IOException) {
                        Result.failure(SourceException.Network(e))
                    } catch (e: SourceException) {
                        Result.failure(e)
                    }
                    if (cont.isActive) cont.resumeWith(out)
                }
            })
        }
    }

    private fun read(r: Response): HtmlResponse {
        val retry = r.header("Retry-After")?.trim()?.toIntOrNull()
        if (r.code in REDIRECTS) return HtmlResponse(r.code, location = r.header("Location"), setCookies = r.headers("Set-Cookie"), retryAfterSeconds = retry)
        val body = r.body ?: return HtmlResponse(r.code, setCookies = r.headers("Set-Cookie"), retryAfterSeconds = retry)
        val src = body.source()
        src.request(maxBytes + 1)
        if (src.buffer.size > maxBytes) throw SourceException.SourceChanged("response too large")
        val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
        return HtmlResponse(r.code, src.buffer.readString(charset), setCookies = r.headers("Set-Cookie"), retryAfterSeconds = retry)
    }

    companion object {
        const val MAX_BYTES = 3L * 1024 * 1024
        internal val REDIRECTS = setOf(301, 302, 303, 307, 308)
    }
}

internal class HtmlPage(val url: HttpUrl, val status: Int, val body: String, val privileged: Boolean = true)

/**
 * Policy layer between a plugin and its [HtmlHttpClient]: https-only fixed domains, manual redirects, and the cookie jar.
 *
 * - Every request and every redirect target must be https on a declared domain. A same-host `http://` hop is upgraded.
 * - Cookies exist only for [cookieHosts]; they are attached only to requests whose host is in that set and are never
 *   stored from responses of any other host.
 * - A POST body (credentials) is only ever re-sent on a 307/308 to the very same scheme/host/port; otherwise the
 *   redirect becomes a body-less GET (or is refused when it would leave the origin).
 * - Only a session [commitVerified] by the caller is persisted, in the legacy `{verified, cookies:[{n,v,e}]}` shape.
 */
internal class HtmlSession(
    private val hosts: Set<String>,
    private val cookieHosts: Set<String>,
    private val secretKey: String?,
    private val store: SecretStore?,
    private val client: HtmlHttpClient,
    private val userAgent: String = USER_AGENT,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Stored(val name: String, val value: String, val expiresAt: Long)

    private val lock = Any()
    private val cookies = LinkedHashMap<String, Stored>()
    private var verified = false

    init {
        load()
    }

    val isVerified: Boolean get() = synchronized(lock) { verified && cookies.isNotEmpty() }

    private fun load() {
        val key = secretKey ?: return
        val raw = try { store?.read(key) } catch (_: Exception) { null } ?: return
        try {
            val o = app.mybooks.sources.SourceJson.parse(raw) as JsonObject
            val originHosts = (o["h"] as? JsonArray)?.map { (it as JsonPrimitive).content }?.toSet()
            // One-time migration from the previous native ABB client, whose sole cookie origin was fixed.
            val legacyAbb = originHosts == null && key == "audiobookbay.session" && cookieHosts == setOf("audiobookbay.lu")
            require(originHosts == cookieHosts || legacyAbb) { "Session origin changed" }
            val arr = o["cookies"] as JsonArray
            val now = clock()
            for (c in arr) {
                val co = c as JsonObject
                val s = Stored((co["n"] as JsonPrimitive).content, (co["v"] as JsonPrimitive).content, (co["e"] as? JsonPrimitive)?.longOrNull ?: Long.MAX_VALUE)
                if (s.expiresAt > now) cookies[s.name] = s
            }
            verified = (o["verified"] as? JsonPrimitive)?.booleanOrNull == true && cookies.isNotEmpty()
            if (legacyAbb && verified) persistLocked()
        } catch (_: Exception) {
            cookies.clear()
            verified = false
            runCatching { store?.delete(key) } // corrupt blob: drop it
        }
    }

    /** Persists cookies as a verified session. Call only after the session was checked against the site. */
    fun commitVerified() = synchronized(lock) {
        verified = true
        persistLocked()
    }

    /** Forgets cookies in memory and in the store. */
    fun clear() = synchronized(lock) {
        cookies.clear()
        verified = false
        secretKey?.let { k -> runCatching { store?.delete(k) } }
        Unit
    }

    suspend fun get(url: HttpUrl): HtmlPage = send(url, null)

    /** POSTs [form] to [url]. [url] must be on a cookie host: credentials never go anywhere else. */
    suspend fun post(url: HttpUrl, form: List<Pair<String, String>>): HtmlPage {
        if (url.host !in cookieHosts) throw SourceException.SourceChanged("form posts to ${url.host}; this origin is not supported")
        return send(url, form)
    }

    private suspend fun send(start: HttpUrl, form: List<Pair<String, String>>?): HtmlPage {
        var url = start
        var body = form
        var bodyOrigin = start
        var privileged = form != null
        for (hop in 0..MAX_REDIRECTS) {
            requireDeclared(url)
            val headers = LinkedHashMap<String, String>()
            headers["Accept"] = "text/html,application/xhtml+xml"
            headers["User-Agent"] = userAgent
            cookieHeader(url)?.let { headers["Cookie"] = it }
            privileged = privileged || "Cookie" in headers
            val r = client.execute(HtmlRequest(url, headers, body))
            absorb(url, r.setCookies)
            if (r.status in OkHttpHtmlClient.REDIRECTS) {
                val loc = r.location ?: throw SourceException.SourceChanged("redirect without Location")
                val target = url.resolve(loc) ?: throw SourceException.SourceChanged("invalid redirect target")
                val next = upgrade(target) ?: throw SourceException.SourceChanged("redirect to ${target.scheme}://${target.host}; this origin is not supported")
                if (body != null) {
                    if (r.status == 307 || r.status == 308) {
                        // Method and body (credentials) are preserved: only to exactly the origin the form was posted to.
                        if (!sameOrigin(next, bodyOrigin)) throw SourceException.SourceChanged("sign-in redirected to another origin; credentials were not forwarded")
                    } else body = null
                }
                url = next
                continue
            }
            return HtmlPage(url, r.status, checkedBody(r), privileged)
        }
        throw SourceException.SourceChanged("too many redirects")
    }

    private fun checkedBody(r: HtmlResponse): String {
        when (r.status) {
            429 -> throw SourceException.RateLimited(r.retryAfterSeconds)
            401, 403 -> throw SourceException.AuthRequired(r.status)
            in 400..599 -> throw SourceException.BadStatus(r.status)
        }
        if (r.body.length > HtmlPageLimits.MAX_CHARS) throw SourceException.SourceChanged("response too large")
        return r.body
    }

    private fun requireDeclared(url: HttpUrl) {
        if (!url.isHttps || url.host !in hosts || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) {
            throw SourceException.SourceChanged("request to ${url.scheme}://${url.host} is outside the declared domains")
        }
    }

    /** Legacy servers still emit `http://` hops: upgrade a declared host before any request is made. */
    private fun upgrade(url: HttpUrl): HttpUrl? {
        val next = if (url.scheme == "http" && url.port == 80 && url.host in hosts) url.newBuilder().scheme("https").port(443).build() else url
        return next.takeIf { it.isHttps && it.host in hosts && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() }
    }

    private fun sameOrigin(a: HttpUrl, b: HttpUrl) = a.scheme == b.scheme && a.host == b.host && a.port == b.port

    private fun cookieHeader(url: HttpUrl): String? = synchronized(lock) {
        if (url.host !in cookieHosts) return null
        val now = clock()
        cookies.values.removeAll { it.expiresAt <= now }
        if (cookies.isEmpty()) null else cookies.values.joinToString("; ") { "${it.name}=${it.value}" }
    }

    /** Stores cookies set by a response from [url]. Ignored unless [url] is a cookie host; `Cookie.parse` rejects foreign Domain attributes. */
    private fun absorb(url: HttpUrl, setCookies: List<String>) {
        if (setCookies.isEmpty() || url.host !in cookieHosts) return
        val parsed = setCookies.mapNotNull { Cookie.parse(url, it) }
        if (parsed.isEmpty()) return
        synchronized(lock) {
            val now = clock()
            for (c in parsed) {
                if (!c.hostOnly && c.domain !in cookieHosts) continue
                if (c.expiresAt <= now) cookies.remove(c.name)
                else cookies[c.name] = Stored(c.name, c.value, if (c.persistent) c.expiresAt else Long.MAX_VALUE)
            }
            if (verified) persistLocked()
        }
    }

    private fun persistLocked() {
        val key = secretKey ?: return
        val arr = JsonArray(cookies.values.map { JsonObject(mapOf("n" to JsonPrimitive(it.name), "v" to JsonPrimitive(it.value), "e" to JsonPrimitive(it.expiresAt))) })
        store?.write(key, JsonObject(mapOf("verified" to JsonPrimitive(true), "h" to JsonArray(cookieHosts.sorted().map(::JsonPrimitive)), "cookies" to arr)).toString())
    }

    companion object {
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36 MyAudiobooks"
        private const val MAX_REDIRECTS = 5
    }
}

internal object HtmlPageLimits {
    const val MAX_CHARS = 3 * 1024 * 1024
}
