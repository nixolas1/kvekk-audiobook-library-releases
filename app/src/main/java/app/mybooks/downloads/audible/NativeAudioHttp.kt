package app.mybooks.downloads.audible

import app.mybooks.downloads.TransferFailure
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Bounded unauthenticated CDN/provisioning transport; no account headers cross redirects. */
internal class NativeAudioHttp(client: OkHttpClient = OkHttpClient()) {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(10, TimeUnit.MINUTES).build()
    private data class Reply<T>(val location: String?, val value: T?)
    suspend fun manifest(url: String): Pair<String, ByteArray> = withTimeout(45_000) {
        get(url) { response, current ->
            val body = response.body ?: throw IOException("The audio manifest is empty")
            current to body.byteStream().use { readBounded(it, 2 * 1024 * 1024) }
        }
    }
    suspend fun download(url: String, file: File, onProgress: (Long, Long) -> Unit): Long {
        val offset = file.takeIf { it.isFile }?.length() ?: 0L
        // Match the public player request profile used by AudibleApi/Libation.
        // https://github.com/rmcrackan/AudibleApi/blob/master/AudibleApi/Resources.cs#L10
        // These public headers carry no account credentials; live CDN acceptance is unverified.
        val headers = mapOf(
            "Range" to "bytes=$offset-",
            "User-Agent" to "com.audible.playersdk.player/3.96.1 (Linux;Android 14) AndroidXMedia3/1.3.0",
            "Accept-Encoding" to "identity",
        )
        return get(url, headers, allowCompleteRange = offset > 0) { response, _ ->
            if (response.code == 416) {
                val total = response.header("Content-Range")?.removePrefix("bytes */")?.toLongOrNull()
                if (total != offset || offset <= 0) throw IOException("The native audio range is unavailable")
                onProgress(offset, offset)
                return@get offset
            }
            val body = response.body ?: throw IOException("The audio download is empty")
            val append = response.code == 206
            val range = if (append) Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+|\\*)").matchEntire(response.header("Content-Range").orEmpty()) else null
            if (append && (range == null || range.groupValues[1].toLongOrNull() != offset)) throw IOException("The native audio range does not match")
            val total = if (append) {
                val end = range!!.groupValues[2].toLongOrNull() ?: throw IOException("The native audio range is invalid")
                val complete = range.groupValues[3].toLongOrNull() ?: throw IOException("The complete native audio size is unknown")
                if (end < offset || end != complete - 1 || (body.contentLength() >= 0 && body.contentLength() != end - offset + 1))
                    throw IOException("The native audio response is not the complete remaining file")
                complete
            } else body.contentLength().takeIf { it > 0 } ?: throw NativeAudioUnsupported()
            val maximum = minOf(16L * 1024 * 1024 * 1024, file.parentFile!!.usableSpace + offset - 64L * 1024 * 1024)
            if (maximum <= 0 || total > maximum) throw TransferFailure("Free more storage to download this audiobook.")
            var done = if (append) offset else 0L
            body.byteStream().use { input -> java.io.FileOutputStream(file, append).use { output ->
                val bytes = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(bytes)
                    if (count < 0) break
                    done += count
                    if (done > maximum) throw TransferFailure("Free more storage to download this audiobook.")
                    output.write(bytes, 0, count)
                    onProgress(done, total)
                }
            } }
            if (done <= 0 || (total > 0 && total != done)) throw IOException("The audio download is incomplete")
            done
        }
    }
    suspend fun provision(url: String, data: ByteArray): ByteArray {
        val safe = NativeAudioPolicy.https(url)
        // Match current Media3/Widevine provisioning: the challenge is JSON POST data,
        // not a query parameter. Preserve the CDM's original endpoint and query.
        val body = JSONObject().put("signedRequest", data.toString(Charsets.UTF_8)).toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        return execute(Request.Builder().url(safe).post(body).build()) { response ->
            checkStatus(response)
            val body = response.body ?: throw IOException("Native DRM provisioning returned no data")
            body.byteStream().use { readBounded(it, 1024 * 1024) }
        }
    }
    private suspend fun <T> get(initial: String, headers: Map<String, String> = emptyMap(), allowCompleteRange: Boolean = false, consume: (Response, String) -> T): T {
        var url = NativeAudioPolicy.https(initial)
        repeat(6) {
            val current = url
            val reply = execute(Request.Builder().url(current).get().apply { headers.forEach { (key, value) -> header(key, value) } }.build()) { response ->
                if (response.code in listOf(301, 302, 303, 307, 308)) {
                    val next = response.header("Location")?.let { response.request.url.resolve(it) } ?: throw IOException("The audio redirect is invalid")
                    Reply<T>(NativeAudioPolicy.https(next.toString()), null)
                } else { if (!(allowCompleteRange && response.code == 416)) checkStatus(response); Reply(null, consume(response, current)) }
            }
            reply.location?.let { url = it } ?: return reply.value!!
        }
        throw IOException("The audio returned too many redirects")
    }
    private fun checkStatus(response: Response) {
        if (response.code !in 200..299) throw TransferFailure(when (response.code) {
            401, 403 -> "The audio server rejected this download link. Retry to request a fresh link."
            429 -> "Audible is limiting requests. Wait before trying again."
            else -> "The native audio download could not be opened."
        }, retryable = response.code >= 500, httpStatus = response.code)
    }
    private suspend fun <T> execute(request: Request, consume: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) { if (continuation.isActive) continuation.resumeWithException(IOException("Native audio connection failed")) }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val value = response.use(consume)
                    if (continuation.isActive) continuation.resume(value)
                } catch (error: Throwable) { if (continuation.isActive) continuation.resumeWithException(error) }
            }
        })
    }
    private fun readBounded(input: java.io.InputStream, limit: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val bytes = ByteArray(8192)
        while (true) {
            val count = input.read(bytes)
            if (count < 0) break
            if (output.size() + count > limit) throw IOException("Native audio response is too large")
            output.write(bytes, 0, count)
        }
        return output.toByteArray()
    }
}
