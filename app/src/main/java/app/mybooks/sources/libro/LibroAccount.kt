package app.mybooks.sources.libro

import android.content.Context
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.auth.AndroidSecretStore
import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.IOException

/** Token-only account storage; passwords exist only for the user-requested sign-in call. */
class LibroAccount internal constructor(private val secrets: SecretStore, client: OkHttpClient) {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false).cookieJar(CookieJar.NO_COOKIES).build()
    private val mutex = Mutex()
    private val generation = java.util.concurrent.atomic.AtomicLong()
    fun isSignedIn() = secrets.read(KEY) != null
    internal fun sessionGeneration() = generation.get()
    fun disconnect() { synchronized(generation) { generation.incrementAndGet(); secrets.delete(KEY) } }
    suspend fun signIn(email: String, password: String): Unit = withContext(Dispatchers.IO) { mutex.withLock {
        val epoch = generation.get()
        require(email.isNotBlank() && password.isNotBlank()) { "Enter your Libro.fm email and password." }
        val body = FormBody.Builder().add("grant_type", "password").add("username", email.trim()).add("password", password).build()
        val result = requireNotNull(request("https://libro.fm/oauth/token".toHttpUrl(), body = body))
        currentCoroutineContext().ensureActive()
        val token = result.optString("access_token").takeIf { it.isNotBlank() && it.length <= 16384 && it.none(Char::isISOControl) }
            ?: throw IOException("Libro.fm did not return an account token.")
        require(result.optString("token_type").equals("bearer", true)) { "Libro.fm returned an unsupported sign-in response." }
        synchronized(generation) {
            check(epoch == generation.get()) { "Libro.fm sign-in was cancelled." }
            secrets.write(KEY, token)
            generation.incrementAndGet()
        }
    } }
    suspend fun library(): List<CatalogBook> = withContext(Dispatchers.IO) { mutex.withLock {
        val epoch = generation.get()
        val token = secrets.read(KEY) ?: throw IOException("Sign in to Libro.fm first.")
        val books = mutableListOf<CatalogBook>()
        val visited = mutableSetOf<String>()
        var next: HttpUrl? = "https://libro.fm/api/v10/library".toHttpUrl()
        while (next != null) {
            currentCoroutineContext().ensureActive()
            check(epoch == generation.get()) { "Libro.fm account changed. Sync again." }
            require(visited.size < 100 && visited.add(next.toString())) { "Libro.fm returned unsupported library pagination." }
            val page = requireNotNull(request(next, token))
            val rows = page.optJSONArray("audiobooks") ?: throw IOException("Libro.fm returned an unsupported library response.")
            require(rows.length() <= 10000 && books.size + rows.length() <= 50000) { "This Libro.fm library is too large to sync." }
            for (i in 0 until rows.length()) books.add(LibroParser.owned(rows.getJSONObject(i)))
            val raw = page.opt("next_page")?.takeUnless { it == JSONObject.NULL }?.toString()?.takeIf(String::isNotBlank)
            next = if (raw == null) null else {
                val resolved = if (raw.toIntOrNull() != null) "https://libro.fm/api/v10/library?page=$raw".toHttpUrl() else next.resolve(raw)
                require(resolved != null && allowedLibrary(resolved)) { "Libro.fm returned unsupported library pagination." }
                resolved
            }
        }
        check(epoch == generation.get()) { "Libro.fm account changed. Sync again." }
        books.distinctBy { it.id }
    } }
    /** Null means this owned title has no supported packaged M4B; MP3 ZIP remains on the official Files page. */
    suspend fun m4bUrl(isbn: String): String? = withContext(Dispatchers.IO) { mutex.withLock {
        require(Regex("[0-9]{13}").matches(isbn))
        val epoch = generation.get()
        val token = secrets.read(KEY) ?: throw IOException("Sign in to Libro.fm first.")
        val result = request("https://libro.fm/api/v10/audiobooks/$isbn/packaged_m4b".toHttpUrl(), token, missingAllowed = true) ?: return@withLock null
        currentCoroutineContext().ensureActive()
        check(epoch == generation.get()) { "Libro.fm account changed. Sync again." }
        val url = result.optString("m4b_url")
        require(allowedDelivery(url)) { "Libro.fm returned an unsupported audio delivery link. Use Files in your Libro.fm library." }
        url
    } }
    private fun request(url: HttpUrl, token: String? = null, body: RequestBody? = null, missingAllowed: Boolean = false): JSONObject? {
        require(url.isHttps && url.host == "libro.fm" && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
            (url.encodedPath == "/oauth/token" || allowedLibrary(url) || Regex("/api/v10/audiobooks/[0-9]{13}/packaged_m4b").matches(url.encodedPath)))
        val builder = Request.Builder().url(url).header("User-Agent", "okhttp/5.3.2").header("X-LibroFm-AppVer", "7.34.8")
        if (token != null) builder.header("Authorization", "Bearer $token")
        if (body != null) builder.post(body)
        try {
            http.newCall(builder.build()).execute().use { response ->
                if (missingAllowed && response.code == 404) return null
                if (!response.isSuccessful) throw IOException(when (response.code) {
                    401, 403 -> "Libro.fm declined access. Check your sign-in or reconnect your account."
                    429 -> "Libro.fm is receiving too many requests. Try again later."
                    else -> "Libro.fm is unavailable. Try again later."
                })
                val input = response.body ?: throw IOException("Libro.fm returned an empty response.")
                require(input.contentLength() <= MAX_BYTES) { "Libro.fm returned too much data." }
                val source = input.source(); val buffer = okio.Buffer()
                while (buffer.size <= MAX_BYTES && source.read(buffer, 8192) != -1L) Unit
                require(buffer.size <= MAX_BYTES) { "Libro.fm returned too much data." }
                return try { JSONObject(buffer.readUtf8()) } catch (_: Exception) { throw IOException("Libro.fm returned an unsupported response.") }
            }
        } catch (error: IOException) {
            if (error.message?.startsWith("Libro.fm ") == true) throw error
            throw IOException("Libro.fm could not be reached. Check your connection and try again.")
        }
    }
    companion object {
        private const val KEY = "librofm.account.v1"
        private const val MAX_BYTES = 8L * 1024 * 1024
        private fun allowedLibrary(url: HttpUrl) = url.isHttps && url.host == "libro.fm" && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() && url.fragment == null && url.encodedPath == "/api/v10/library" && url.queryParameterNames.all { it == "page" || it == "per_page" }
        internal fun allowedDelivery(raw: String): Boolean {
            val url = raw.toHttpUrlOrNull() ?: return false
            val host = url.host
            val provider = host == "libro.fm" || host.endsWith(".libro.fm")
            val signedAmazon = (host.endsWith(".amazonaws.com") || host.endsWith(".cloudfront.net")) && url.queryParameterNames.any { it.equals("X-Amz-Signature", true) || it.equals("Signature", true) }
            return url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() && url.fragment == null && (provider || signedAmazon) &&
                url.queryParameterNames.none { it.lowercase() in setOf("password", "access_token", "refresh_token", "authorization") }
        }
        @Volatile private var instance: LibroAccount? = null
        fun get(context: Context): LibroAccount = instance ?: synchronized(this) {
            instance ?: LibroAccount(AndroidSecretStore(context.applicationContext), OkHttpClient.Builder().connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(45, java.util.concurrent.TimeUnit.SECONDS).callTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build()).also { instance = it }
        }
    }
}
