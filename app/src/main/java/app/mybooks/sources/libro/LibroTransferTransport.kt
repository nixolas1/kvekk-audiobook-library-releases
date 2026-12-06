package app.mybooks.sources.libro

import app.mybooks.downloads.ScopedHttpResponse
import app.mybooks.downloads.ScopedHttpTransport
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Signed delivery only. Account tokens and cookies never enter this transport. */
internal class LibroTransferTransport(client: OkHttpClient = OkHttpClient()) : ScopedHttpTransport {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false).cookieJar(CookieJar.NO_COOKIES)
        .connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    override fun validate(url: String) { require(LibroAccount.allowedDelivery(url)) { "Unsupported Libro.fm audio delivery. Sync your library and retry." } }
    override suspend fun open(url: String, headers: Map<String, String>): ScopedHttpResponse {
        var current = url.toHttpUrl()
        repeat(6) {
            validate(current.toString())
            val request = Request.Builder().url(current)
            headers.filterKeys { it.equals("Range", true) || it.equals("If-Range", true) || it.equals("Accept-Encoding", true) }
                .forEach { (key, value) -> request.header(key, value) }
            val call = http.newCall(request.build())
            val response = execute(call)
            if (response.code in setOf(301, 302, 303, 307, 308)) {
                val next = response.header("Location")?.let(current::resolve); response.close()
                current = next ?: throw IOException("Libro.fm returned an invalid audio redirect.")
            } else {
                val mime = response.header("Content-Type").orEmpty().lowercase()
                if (response.isSuccessful && (mime.startsWith("text/") || mime.contains("json") || mime.contains("xml") || mime.contains("zip"))) {
                    response.close(); throw IOException("Libro.fm did not return a supported M4B file.")
                }
                return ScopedHttpResponse(response, call::cancel)
            }
        }
        throw IOException("Libro.fm returned too many audio redirects.")
    }
    private suspend fun execute(call: Call): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) { if (continuation.isActive) continuation.resumeWithException(IOException("Libro.fm audio could not be reached. Sync and retry.")) }
            override fun onResponse(call: Call, response: Response) { if (continuation.isActive) continuation.resume(response) else response.close() }
        })
    }
}
