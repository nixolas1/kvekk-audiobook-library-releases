package app.mybooks.sources.kobo

import android.content.Context
import app.mybooks.sources.auth.AndroidSecretStore
import app.mybooks.sources.auth.SecretStore
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** User-mediated Kobo activation. No browser cookies or device account credentials are imported. */
class KoboAccount internal constructor(private val secrets: SecretStore, http: OkHttpClient) {
    private val http = http.newBuilder().followRedirects(false).followSslRedirects(false).cookieJar(okhttp3.CookieJar.NO_COOKIES).build()
    class Activation(val code: String, val verificationUrl: String)
    private class Pending(val device: String, val serial: String, val poll: HttpUrl)
    private class Session(val device: String, val serial: String, val access: String, val refresh: String, val epoch: Long)
    private class Reply(val code: Int, val body: String, val sync: String?, val token: String?)
    private val mutex = Mutex()
    @Volatile private var pending: Pending? = null
    private val generation = java.util.concurrent.atomic.AtomicLong()

    fun isSignedIn(): Boolean = secrets.read(KEY) != null
    fun disconnect() { synchronized(generation) { generation.incrementAndGet(); pending = null; secrets.delete(KEY) } }

    suspend fun beginActivation(): Activation = withContext(Dispatchers.IO) { mutex.withLock {
        val epoch = generation.get()
        val device = randomHex(32)
        val serial = randomHex(16)
        val url = "https://auth.kobobooks.com/ActivateOnWeb".toHttpUrl().newBuilder()
            .addQueryParameter("pwspid", PLATFORM).addQueryParameter("wsa", "Kobo")
            .addQueryParameter("pwsdid", device).addQueryParameter("pwsav", PROTOCOL_VERSION)
            .addQueryParameter("pwsdm", PLATFORM).addQueryParameter("pwspos", "Android")
            .addQueryParameter("pwspov", "NA").build()
        val html = request(url).body
        val pollPath = Regex("data-poll-endpoint=[\"']([^\"']+)[\"']").find(html)?.groupValues?.get(1)
            ?.replace("&amp;", "&") ?: throw IOException("Kobo activation is unavailable. Try again later.")
        val poll = "https://auth.kobobooks.com".toHttpUrl().resolve(pollPath)
            ?: throw IOException("Kobo returned an unsupported activation page.")
        require(poll.scheme == "https" && poll.host == "auth.kobobooks.com" && poll.port == 443 &&
            poll.username.isEmpty() && poll.password.isEmpty() && isPollPath(poll.encodedPath)) {
            "Kobo returned an unsupported activation endpoint."
        }
        val code = Regex("%26code%3D([0-9]{4,12})", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)
            ?: throw IOException("Kobo did not provide an activation code.")
        synchronized(generation) {
            check(generation.get() == epoch) { "Kobo sign-in was cancelled." }
            pending = Pending(device, serial, poll)
        }
        Activation(code, "https://www.kobo.com/activate")
    } }

    suspend fun pollActivation(): Boolean = withContext(Dispatchers.IO) { mutex.withLock {
        val epoch = generation.get()
        val activation = pending ?: throw IOException("Start Kobo sign-in again.")
        val result = json(request(activation.poll, emptyPost = true).body)
        if (result.optString("Status") != "Complete") return@withLock false
        val key = activationUserKey(result.optString("RedirectUrl"))
        val payload = devicePayload(activation.device, activation.serial).put("UserKey", key)
        val tokens = json(request(DEVICE.toHttpUrl(), payload).body)
        synchronized(generation) {
            check(generation.get() == epoch) { "Kobo sign-in was cancelled." }
            persist(tokens, activation.device, activation.serial)
            pending = null
        }
        true
    } }

    /** Existing access is used until Kobo rejects it. The download transport scopes it to the Kobo download origin. */
    suspend fun accessToken(): String = withContext(Dispatchers.IO) { mutex.withLock { load().access } }
    suspend fun refreshAccessToken(): String = withContext(Dispatchers.IO) { mutex.withLock { refresh(load()).access } }

    suspend fun library(): List<KoboBackupBook> = withContext(Dispatchers.IO) { mutex.withLock {
        var session = load()
        fun authenticated(url: HttpUrl, syncToken: String? = null): Reply {
            var reply = request(url, bearer = session.access, syncToken = syncToken, permitUnauthorized = true)
            if (reply.code == 401) {
                session = refresh(session)
                reply = request(url, bearer = session.access, syncToken = syncToken)
            }
            check(generation.get() == session.epoch) { "Kobo sign-in was cancelled." }
            return reply
        }
        val resources = json(authenticated(INIT.toHttpUrl()).body).optJSONObject("Resources")
            ?: throw IOException("Kobo library is unavailable.")
        val syncUrl = resources.optString("library_sync").toHttpUrlOrNullSafe()
        require(syncUrl != null && syncUrl.scheme == "https" && syncUrl.host == "storeapi.kobo.com" &&
            syncUrl.port == 443 && syncUrl.username.isEmpty() && syncUrl.password.isEmpty() &&
            syncUrl.encodedPath == "/v1/library/sync" && syncUrl.fragment == null) { "Kobo returned an unsupported library endpoint." }
        val events = JSONArray()
        var token: String? = null
        var total = 0
        var finished = false
        repeat(50) {
            if (!finished) {
                currentCoroutineContext().ensureActive()
                val reply = authenticated(syncUrl, token)
                total += reply.body.toByteArray().size
                require(total <= MAX_BYTES) { "The Kobo library is too large to sync here." }
                val page = try { JSONArray(reply.body) } catch (_: Exception) { throw IOException("Kobo returned an unsupported library response.") }
                for (i in 0 until page.length()) events.put(page.get(i))
                finished = !reply.sync.equals("continue", true)
                if (!finished) token = reply.token?.takeIf { value -> value.length in 1..8192 }
                    ?: throw IOException("Kobo returned an incomplete library page.")
            }
        }
        require(finished) { "The Kobo library needs too many pages to sync here." }
        KoboLibraryParser.read(events.toString().byteInputStream())
    } }

    private fun refresh(session: Session): Session {
        val epoch = session.epoch
        check(generation.get() == epoch) { "Kobo sign-in was cancelled." }
        val payload = JSONObject().put("AppVersion", PROTOCOL_VERSION).put("PlatformId", PLATFORM)
            .put("ClientKey", clientKey()).put("RefreshToken", session.refresh)
        val response = json(request(REFRESH.toHttpUrl(), payload, session.access).body)
        return synchronized(generation) {
            check(generation.get() == epoch) { "Kobo sign-in was cancelled." }
            persist(response, session.device, session.serial)
        }
    }
    private fun persist(tokens: JSONObject, device: String, serial: String): Session {
        require(tokens.optString("TokenType") == "Bearer") { "Kobo returned an unsupported sign-in response." }
        val access = tokens.optString("AccessToken").takeIf { it.isNotBlank() && !it.contains('\n') && !it.contains('\r') }
            ?: throw IOException("Kobo did not return an access token.")
        val refresh = tokens.optString("RefreshToken").takeIf { it.isNotBlank() }
            ?: throw IOException("Kobo did not return a refresh token.")
        secrets.write(KEY, JSONObject().put("device", device).put("serial", serial).put("access", access).put("refresh", refresh).toString())
        return Session(device, serial, access, refresh, generation.get())
    }
    private fun load(): Session = synchronized(generation) {
        val stored = secrets.read(KEY) ?: throw IOException("Sign in to Kobo first.")
        val obj = json(stored)
        Session(obj.getString("device"), obj.getString("serial"), obj.getString("access"), obj.getString("refresh"), generation.get())
    }
    private fun request(url: HttpUrl, payload: JSONObject? = null, bearer: String? = null, syncToken: String? = null, permitUnauthorized: Boolean = false, emptyPost: Boolean = false): Reply {
        val auth = url.host == "auth.kobobooks.com" && (url.encodedPath == "/ActivateOnWeb" || isPollPath(url.encodedPath))
        val store = url.host == "storeapi.kobo.com" && url.encodedPath in setOf("/v1/auth/device", "/v1/auth/refresh", "/v1/initialization", "/v1/library/sync")
        require(url.scheme == "https" && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() && (auth || store)) { "Unsupported Kobo endpoint." }
        require(bearer == null || store) { "Kobo credentials cannot be sent to this endpoint." }
        val request = Request.Builder().url(url).header("User-Agent", "Kvekk/1.0 (Android; user-authorized Kobo library downloads)")
        if (emptyPost) request.post(ByteArray(0).toRequestBody(null))
        if (payload != null) request.post(payload.toString().toRequestBody("application/json".toMediaType()))
        if (bearer != null) request.header("Authorization", "Bearer $bearer")
        if (syncToken != null) request.header("x-kobo-synctoken", syncToken)
        try {
            http.newCall(request.build()).execute().use { response ->
                if (!(response.isSuccessful || permitUnauthorized && response.code == 401)) {
                    throw IOException(if (response.code in listOf(401, 403)) "Kobo declined access. Sign in again or use Kobo to listen." else "Kobo is unavailable. Try again later.")
                }
                val body = response.body ?: throw IOException("Kobo returned an empty response.")
                require(body.contentLength() <= MAX_BYTES) { "The Kobo response is too large." }
                val bytes = body.byteStream().use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (output.size() <= MAX_BYTES) {
                        val count = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES + 1 - output.size()))
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
                require(bytes.size <= MAX_BYTES) { "The Kobo response is too large." }
                return Reply(response.code, bytes.toString(Charsets.UTF_8), response.header("x-kobo-sync"), response.header("x-kobo-synctoken"))
            }
        } catch (error: IOException) {
            // Transport exceptions may contain bearer URLs or account details.
            if (error.message?.startsWith("Kobo ") == true || error.message?.startsWith("The Kobo ") == true) throw error
            throw IOException("Kobo could not be reached. Check your connection and try again.")
        }
    }
    // This is opaque response data, never a navigation or HTTP destination.
    internal fun activationUserKey(value: String): String {
        val problem = "Kobo returned an unsupported activation response."
        require(value.length in 1..32768 && value.none { it.isISOControl() }) { problem }
        val query = try { java.net.URI(value).rawQuery } catch (_: Exception) { null }
            ?: throw IllegalArgumentException(problem)
        fun decode(part: String): String = try { java.net.URLDecoder.decode(part, "UTF-8") }
            catch (_: IllegalArgumentException) { throw IllegalArgumentException(problem) }
        val keys = query.split('&').map { pair ->
            val split = pair.indexOf('=')
            decode(if (split < 0) pair else pair.substring(0, split)) to
                decode(if (split < 0) "" else pair.substring(split + 1))
        }.filter { it.first == "userKey" }
        require(keys.size == 1) { problem }
        return keys.single().second.also { key ->
            require(key.length in 1..8192 && key.isNotBlank() && key.none { it.isISOControl() }) { problem }
        }
    }

    private fun isPollPath(path: String) = Regex("/(?:[a-z]{2}/[a-z]{2}/)?activateonweb/poll", RegexOption.IGNORE_CASE).matches(path)
    private fun json(value: String): JSONObject = try { JSONObject(value) } catch (_: Exception) { throw IOException("Kobo returned an unsupported response.") }
    private fun String.toHttpUrlOrNullSafe(): HttpUrl? = try { toHttpUrl() } catch (_: IllegalArgumentException) { null }
    private fun clientKey() = Base64.getEncoder().encodeToString(PLATFORM.toByteArray())
    private fun devicePayload(device: String, serial: String) = JSONObject().put("AffiliateName", "Kobo").put("AppVersion", PROTOCOL_VERSION)
        .put("ClientKey", clientKey()).put("DeviceId", device).put("PlatformId", PLATFORM).put("SerialNumber", serial)
    private fun randomHex(bytes: Int): String = ByteArray(bytes).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 255) }

    companion object {
        private const val KEY = "kobo.account.v1"
        private const val PLATFORM = "00000000-0000-0000-0000-000000000373"
        private const val PROTOCOL_VERSION = "4.38.23171"
        private const val DEVICE = "https://storeapi.kobo.com/v1/auth/device"
        private const val REFRESH = "https://storeapi.kobo.com/v1/auth/refresh"
        private const val INIT = "https://storeapi.kobo.com/v1/initialization"
        private const val MAX_BYTES = 8 * 1024 * 1024
        @Volatile private var instance: KoboAccount? = null
        fun get(context: Context): KoboAccount = instance ?: synchronized(this) {
            instance ?: KoboAccount(AndroidSecretStore(context.applicationContext), OkHttpClient.Builder()
                .followRedirects(false).followSslRedirects(false).connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS).build()).also { instance = it }
        }
    }
}
