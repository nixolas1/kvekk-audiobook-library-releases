package app.mybooks.downloads.kobo

import app.mybooks.downloads.ScopedHttpResponse
import app.mybooks.downloads.ScopedHttpTransport
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Account credentials remain ephemeral and are sent only to the exact Kobo download origin. */
internal class KoboTransferTransport(
    token: String,
    private val refreshToken: suspend () -> String,
    private val media: Boolean = true,
    client: OkHttpClient = OkHttpClient(),
) : ScopedHttpTransport {
    @Volatile private var token = token
    private val refreshLock = Mutex()
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .cookieJar(okhttp3.CookieJar.NO_COOKIES).callTimeout(0, TimeUnit.SECONDS)
        .connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    override fun validate(url: String) {
        require(KoboBackup.urlProblem(url, true) == null) { "Unsupported Kobo audio origin. Sync your library again." }
    }

    override suspend fun open(url: String, headers: Map<String, String>): ScopedHttpResponse {
        validate(url)
        var current = url.toHttpUrlOrNull() ?: throw IOException("Invalid Kobo audio address.")
        val fromKobo = current.host == "storedownloads.kobo.com"
        var refreshed = false
        var redirects = 0
        while (redirects <= 5) {
            require(KoboBackup.isAllowedDownloadHop(current, fromKobo, redirects)) { "Unsupported Kobo audio redirect. Sync your library again." }
            val requestToken = token
            val request = KoboBackup.downloadRequest(current, requestToken).newBuilder()
            headers.filterKeys { it.equals("Range", true) || it.equals("If-Range", true) || it.equals("Accept-Encoding", true) }
                .forEach { (key, value) -> request.header(key, value) }
            val call = client.newCall(request.build())
            val response = execute(call)
            if (response.code == 401 && current.host == "storedownloads.kobo.com" && !refreshed) {
                response.close()
                token = refreshLock.withLock { if (token == requestToken) refreshToken() else token }
                refreshed = true
                continue
            }
            if (response.code in setOf(301, 302, 303, 307, 308)) {
                val next = response.header("Location")?.let { current.resolve(it) }
                response.close()
                current = next ?: throw IOException("Kobo returned an invalid audio redirect.")
                redirects++
                continue
            }
            val mime = response.header("Content-Type").orEmpty().lowercase(java.util.Locale.ROOT)
            if (media && response.isSuccessful && (mime.startsWith("text/") || mime.contains("json") || mime.contains("xml"))) {
                response.close()
                throw IOException("Kobo did not return a supported audio file.")
            }
            return ScopedHttpResponse(response, call::cancel)
        }
        throw IOException("Kobo returned too many audio redirects.")
    }

    private suspend fun execute(call: Call): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (continuation.isActive) continuation.resumeWithException(IOException("Kobo audio could not be reached. Sync your library and retry."))
            }
            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) continuation.resume(response) else response.close()
            }
        })
    }
}
