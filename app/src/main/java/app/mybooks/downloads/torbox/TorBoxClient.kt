package app.mybooks.downloads.torbox

import app.mybooks.downloads.UrlRules
import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Minimal client for the official TorBox API (https://api.torbox.app, `/v1/api/...`): verify a key,
 * add a magnet, poll it, and resolve a temporary per-file download link. Nothing is uploaded from
 * the device except the magnet text, and nothing is deleted remotely.
 *
 * Endpoints used (OpenAPI https://api.torbox.app/openapi.json plus the official SDK docs):
 *  - GET  /v1/api/user/me                      Bearer key
 *  - POST /v1/api/torrents/createtorrent       Bearer key, multipart `magnet`, `seed=3` ("don't seed")
 *  - GET  /v1/api/torrents/mylist?id=&bypass_cache=true   Bearer key
 *  - GET  /v1/api/torrents/requestdl?token=&torrent_id=&file_id=   key as `token` query parameter
 *
 * Safety: fixed API host taken from [baseUrl], redirects disabled, caller interceptors and cache dropped
 * (they could log the `token` query), bodies size-capped, no automatic retries (a POST is never replayed),
 * and exception messages never carry the key, a body or a URL.
 */
class TorBoxClient(
    private val secretStore: SecretStore,
    client: OkHttpClient = OkHttpClient(),
    private val baseUrl: HttpUrl = DEFAULT_BASE_URL.toHttpUrl(),
) {
    init {
        require(baseUrl.isHttps || baseUrl.host in LOOPBACK_HOSTS) { "TorBox base URL must be https" }
        require(baseUrl.username.isEmpty() && baseUrl.password.isEmpty()) { "TorBox base URL must not hold credentials" }
    }

    private val http: OkHttpClient = client.newBuilder().apply {
        interceptors().clear()
        networkInterceptors().clear()
    }
        .cache(null)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    /** True when a well-formed key is stored. A corrupt or unreadable entry counts as signed out. */
    fun isAuthenticated(): Boolean = storedKey() != null

    /** Verifies [apiKey] against /user/me and only then stores it. Throws [TorBoxException]. */
    suspend fun signIn(apiKey: String) {
        val key = apiKey.trim()
        if (!validKey(key)) throw TorBoxException.InvalidArgument("The TorBox API key format is not valid.")
        val request = Request.Builder().url(endpoint("user/me")).bearer(key).get().build()
        val data = envelope(execute(request)).get("data")
        if (data !is JsonObject) throw TorBoxException.InvalidResponse("missing user data")
        secretStore.write(KEY_NAME, key)
    }

    /** Removes the local key only; nothing is revoked on TorBox. */
    fun signOut() = secretStore.delete(KEY_NAME)

    /** Adds [magnet] to the account (TorBox reuses an existing/cached copy) and returns the torrent id. */
    suspend fun create(magnet: String): Long {
        if (UrlRules.magnetHash(magnet) == null) {
            throw TorBoxException.InvalidArgument("Only magnet links with a valid info-hash are supported.")
        }
        return withKey { key ->
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("magnet", magnet)
                .addFormDataPart("seed", SEED_DONT_SEED)
                .build()
            val request = Request.Builder().url(endpoint("torrents/createtorrent")).bearer(key).post(body).build()
            val data = envelope(execute(request)).get("data") as? JsonObject
                ?: throw TorBoxException.InvalidResponse("missing data")
            val id = data["torrent_id"].asLong()
            when {
                id != null && id > 0 -> id
                data["queued_id"].asLong() != null -> throw TorBoxException.Queued()
                else -> throw TorBoxException.InvalidResponse("missing torrent id")
            }
        }
    }

    /** Current state of torrent [id]. Handles `data` as a single object or a list. */
    suspend fun status(id: Long): TorBoxStatus {
        if (id <= 0) throw TorBoxException.InvalidArgument("Invalid TorBox torrent id.")
        return withKey { key ->
            val url = endpoint("torrents/mylist").newBuilder()
                .addQueryParameter("id", id.toString())
                .addQueryParameter("bypass_cache", "true")
                .build()
            val data = envelope(execute(Request.Builder().url(url).bearer(key).get().build())).get("data")
            val item = when (data) {
                is JsonObject -> data
                is JsonArray -> data.filterIsInstance<JsonObject>().let { l ->
                    l.firstOrNull { it["id"].asLong() == id } ?: l.singleOrNull()?.takeIf { it["id"] == null }
                }
                else -> null
            } ?: throw TorBoxException.NotFound()
            if (item["id"].asLong().let { it != null && it != id }) throw TorBoxException.NotFound()
            parseStatus(id, item)
        }
    }

    /**
     * Temporary https link for one file. The raw link is returned to the caller only; it is never logged,
     * stored or placed in an exception here. It must be https, userinfo-free and fragment-free.
     * TorBox may embed the account key; those links may only target TorBox's own download hosts.
     */
    suspend fun downloadUrl(torrentId: Long, fileId: Int): String {
        if (torrentId <= 0 || fileId < 0) throw TorBoxException.InvalidArgument("Invalid TorBox file reference.")
        return withKey { key ->
            val url = endpoint("torrents/requestdl").newBuilder()
                .addQueryParameter("token", key)
                .addQueryParameter("torrent_id", torrentId.toString())
                .addQueryParameter("file_id", fileId.toString())
                .build()
            val data = envelope(execute(Request.Builder().url(url).get().build())).get("data")
            val raw = (data as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: throw TorBoxException.InvalidResponse("missing link")
            if (!safeLink(raw, key)) throw TorBoxException.UnsafeUrl()
            raw
        }
    }

    // ---- key handling -------------------------------------------------------------------------

    private fun storedKey(): String? {
        val raw = try { secretStore.read(KEY_NAME) } catch (ignored: Exception) { return null } ?: return null
        if (validKey(raw)) return raw
        try { secretStore.delete(KEY_NAME) } catch (ignored: Exception) { }
        return null
    }

    /** Runs [block] with the stored key; a verifiable auth failure removes that key (if still current). */
    private suspend fun <T> withKey(block: suspend (String) -> T): T {
        val key = storedKey() ?: throw TorBoxException.NotSignedIn()
        try {
            return block(key)
        } catch (e: TorBoxException.Auth) {
            val cleared = try {
                if (secretStore.read(KEY_NAME) == key) { secretStore.delete(KEY_NAME); true } else false
            } catch (ignored: Exception) { false }
            throw TorBoxException.Auth(cleared, e.code)
        }
    }

    private fun validKey(k: String) = k.length in 8..256 && k.all { it.code in 0x21..0x7E }

    private fun Request.Builder.bearer(key: String) = header("Authorization", "Bearer $key")

    private fun endpoint(path: String): HttpUrl = baseUrl.newBuilder().addPathSegments("v1/api/$path").build()

    // ---- transport ----------------------------------------------------------------------------

    private class Reply(val status: Int, val retryAfter: Int?, val json: JsonObject?)

    private suspend fun execute(request: Request): Reply = suspendCancellableCoroutine { cont ->
        val call: Call = http.newCall(request.newBuilder()
            .header("Accept", "application/json")
            .header("User-Agent", "MyAudiobooks-Android")
            .build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(TorBoxException.Network())
            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use(::read)
                } catch (e: TorBoxException) {
                    cont.resumeWithException(e); return
                } catch (e: IOException) {
                    cont.resumeWithException(TorBoxException.Network()); return
                } catch (e: Exception) {
                    cont.resumeWithException(TorBoxException.InvalidResponse()); return
                }
                cont.resume(result)
            }
        })
    }

    private fun read(r: Response): Reply {
        if (r.code in 300..399) throw TorBoxException.InvalidResponse("unexpected redirect")
        val body = r.body ?: return Reply(r.code, null, null)
        if (body.contentLength() > MAX_BODY_BYTES) throw TorBoxException.InvalidResponse("response too large")
        val source = body.source()
        val buf = Buffer()
        while (buf.size <= MAX_BODY_BYTES) if (source.read(buf, 8192) == -1L) break
        if (buf.size > MAX_BODY_BYTES) throw TorBoxException.InvalidResponse("response too large")
        val json = try {
            Json.parseToJsonElement(buf.readUtf8()) as? JsonObject
        } catch (ignored: Exception) {
            null
        }
        val retry = r.header("Retry-After")?.trim()?.toIntOrNull()?.coerceIn(0, MAX_RETRY_AFTER)
        return Reply(r.code, retry, json)
    }

    /** Returns the JSON envelope of a successful reply, or throws the classified failure. */
    private fun envelope(reply: Reply): JsonObject {
        val json = reply.json
        val code = (json?.get("error") as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.takeIf { CODE_SHAPE.matches(it) }
        val success = (json?.get("success") as? JsonPrimitive)?.booleanOrNull
        if (reply.status in 200..299 && json != null && success != false) return json
        if (reply.status in 200..299 && json == null) throw TorBoxException.InvalidResponse("not JSON")
        throw classify(reply.status, code, reply.retryAfter)
    }

    private fun classify(status: Int, code: String?, retryAfter: Int?): TorBoxException = when {
        status == 401 || code in AUTH_CODES -> TorBoxException.Auth(code = code)
        status == 429 -> TorBoxException.RateLimited(retryAfter, code)
        code == "PLAN_RESTRICTED_FEATURE" || status == 403 -> TorBoxException.PlanRestricted(code)
        code in LIMIT_CODES -> TorBoxException.LimitReached(code)
        status == 404 || code == "ITEM_NOT_FOUND" -> TorBoxException.NotFound(code)
        status >= 500 -> TorBoxException.Server()
        else -> TorBoxException.Rejected(code)
    }

    // ---- parsing ------------------------------------------------------------------------------

    private fun parseStatus(id: Long, o: JsonObject): TorBoxStatus {
        val files = (o["files"] as? JsonArray).orEmpty().mapNotNull { f ->
            val fo = f as? JsonObject ?: return@mapNotNull null
            val fid = fo["id"].asLong()?.takeIf { it in 0..Int.MAX_VALUE } ?: return@mapNotNull null
            val name = clean(fo["name"].asString() ?: fo["short_name"].asString(), 512) ?: return@mapNotNull null
            TorBoxFile(fid.toInt(), name, (fo["size"].asLong() ?: 0L).coerceAtLeast(0))
        }
        val total = (o["size"].asLong() ?: files.sumOf { it.sizeBytes }).coerceAtLeast(0)
        val finished = (o["download_finished"] as? JsonPrimitive)?.booleanOrNull == true
        val present = (o["download_present"] as? JsonPrimitive)?.booleanOrNull ?: true
        val ready = finished && present && files.isNotEmpty()
        val progress = ((o["progress"] as? JsonPrimitive)?.doubleOrNull ?: if (finished) 1.0 else 0.0).coerceIn(0.0, 1.0)
        val downloaded = if (ready) total else (total * progress).toLong()
        val detail = clean(o["download_state"].asString(), 64) ?: if (ready) "ready" else "pending"
        return TorBoxStatus(id, clean(o["name"].asString(), 512) ?: "", files, ready, downloaded, total, detail)
    }

    /** Key-bearing links are part of TorBox's protocol, but must never send the key to other hosts. */
    private fun safeLink(raw: String, key: String): Boolean {
        if (raw.length > MAX_LINK || raw.any { it.isWhitespace() || it.isISOControl() }) return false
        if ('#' in raw) return false
        val url = UrlRules.httpsUrl(raw) ?: return false
        val carriesKey = key in raw || url.pathSegments.any { key in it } ||
            (0 until url.querySize).any { key in url.queryParameterName(it) || key in url.queryParameterValue(it).orEmpty() }
        if (carriesKey && (url.port != 443 || key in url.host || !isTorBoxDownloadHost(url.host))) return false
        return url.fragment == null && url.username.isEmpty() && url.password.isEmpty()
    }

    private fun clean(s: String?, max: Int): String? =
        s?.filterNot { it.isISOControl() }?.trim()?.take(max)?.takeIf { it.isNotEmpty() }

    private fun JsonElement?.asString(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonElement?.asLong(): Long? {
        val p = this as? JsonPrimitive ?: return null
        if (p is JsonNull || p.isString) return null
        val d = p.doubleOrNull ?: return null
        return if (d == Math.rint(d) && Math.abs(d) < 9.0e15) d.toLong() else null
    }

    companion object {
        // Official allowlist: https://support.torbox.app/en/articles/12667085
        private val DOWNLOAD_DOMAINS = setOf(
            "torbox.app", "tb-cdn.cx", "tb-cdn.io", "tb-cdn.pw", "tb-cdn.sh",
            "tb-cdn.st", "tb-cdn.to", "tb-cdn.earth",
        )
        internal fun isTorBoxDownloadHost(host: String): Boolean {
            val normalized = host.removeSuffix(".").lowercase()
            return DOWNLOAD_DOMAINS.any { normalized == it || normalized.endsWith(".$it") }
        }

        const val KEY_NAME = "torbox.api.v1"
        const val DEFAULT_BASE_URL = "https://api.torbox.app/"
        /** Documented `seed` value: 1 auto, 2 seed, 3 don't seed. */
        private const val SEED_DONT_SEED = "3"
        private const val MAX_BODY_BYTES = 2L * 1024 * 1024
        private const val MAX_LINK = 4096
        private const val MAX_RETRY_AFTER = 3600
        private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "[::1]", "::1")
        private val CODE_SHAPE = Regex("[A-Z0-9_]{3,40}")
        private val AUTH_CODES = setOf("NO_AUTH", "BAD_TOKEN", "AUTH_ERROR")
        private val LIMIT_CODES = setOf("ACTIVE_LIMIT", "MONTHLY_LIMIT", "COOLDOWN_LIMIT", "DOWNLOAD_TOO_LARGE")
    }
}
