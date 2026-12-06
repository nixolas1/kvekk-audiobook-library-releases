package app.mybooks.sources

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class FetchResult(val status: Int, val body: String, val retryAfterSeconds: Int? = null)

/** Minimal GET transport so sources are testable without a network. */
fun interface HttpFetcher {
    /** GET [url]. Redirects may only stay within [allowedHosts]. Throws [SourceException]. */
    suspend fun get(url: String, allowedHosts: Set<String>): FetchResult
}

class OkHttpFetcher(
    client: OkHttpClient = OkHttpClient(),
    private val maxBytes: Long = MAX_RESPONSE_BYTES,
) : HttpFetcher {
    private val client = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    override suspend fun get(url: String, allowedHosts: Set<String>): FetchResult {
        var current: HttpUrl = UrlPolicy.requireAllowedHttps(url, allowedHosts, "request URL")
        for (attempt in 0..MAX_REDIRECTS) {
            val request = Request.Builder().url(current)
                .header("Accept", "application/json")
                .header("User-Agent", "MyAudiobooks-Android")
                .get().build()
            val outcome = execute(client.newCall(request)).use { r -> read(r, current, allowedHosts) }
            when (outcome) {
                is Outcome.Done -> return outcome.result
                is Outcome.Redirect -> current = outcome.to
            }
        }
        throw SourceException.SourceChanged("too many redirects")
    }

    private sealed interface Outcome {
        class Done(val result: FetchResult) : Outcome
        class Redirect(val to: HttpUrl) : Outcome
    }

    private fun read(r: Response, current: HttpUrl, allowedHosts: Set<String>): Outcome {
        if (r.code in REDIRECT_CODES) {
            val location = r.header("Location") ?: throw SourceException.SourceChanged("redirect without Location")
            val next = current.resolve(location) ?: throw SourceException.SourceChanged("invalid redirect target")
            return try {
                Outcome.Redirect(UrlPolicy.requireAllowedHttps(next.toString(), allowedHosts, "redirect target"))
            } catch (e: SourceException.InvalidPackage) {
                throw SourceException.SourceChanged("redirect to a host outside the declared domains", e)
            }
        }
        val rb = r.body ?: throw SourceException.SourceChanged("empty response")
        if (rb.contentLength() > maxBytes) throw SourceException.SourceChanged("response larger than $maxBytes bytes")
        val body = try {
            readBounded(rb)
        } catch (e: IOException) {
            throw SourceException.Network(e)
        }
        return Outcome.Done(FetchResult(r.code, body, r.header("Retry-After")?.trim()?.toIntOrNull()))
    }

    private fun readBounded(rb: okhttp3.ResponseBody): String {
        val source = rb.source()
        val buf = okio.Buffer()
        while (buf.size <= maxBytes) {
            if (source.read(buf, 8192) == -1L) return buf.readUtf8()
        }
        throw SourceException.SourceChanged("response larger than $maxBytes bytes")
    }

    private suspend fun execute(call: Call): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWithException(SourceException.Network(e))
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
    }

    companion object {
        const val MAX_RESPONSE_BYTES = 2L * 1024 * 1024
        const val MAX_REDIRECTS = 3
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}

/** Maps non-2xx statuses to typed errors; returns the body on success. */
internal fun FetchResult.requireOk(): String = when (status) {
    in 200..299 -> body
    401, 403 -> throw SourceException.AuthRequired(status)
    429 -> throw SourceException.RateLimited(retryAfterSeconds)
    else -> throw SourceException.BadStatus(status)
}
