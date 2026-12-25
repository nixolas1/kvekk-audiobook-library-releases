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
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Bounded unauthenticated CDN/provisioning transport; no account headers cross redirects. */
internal class NativeAudioHttp(client: OkHttpClient = OkHttpClient()) {
    private companion object {
        const val MAX_DOWNLOAD_BYTES = 16L * 1024 * 1024 * 1024
        const val SPACE_RESERVE = 64L * 1024 * 1024
        const val MAX_DOWNLOAD_RETRIES = 3
        const val MAX_DOWNLOAD_SLICES = 4096
        val RANGE = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")
    }
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        // A call includes the entire streamed body. A fixed wall-clock limit makes large books fail
        // even when the connection is healthy; readTimeout and cancellation still bound the call.
        .callTimeout(0, TimeUnit.SECONDS).build()
    private data class Reply<T>(val location: String?, val value: T?)
    suspend fun manifest(url: String): Pair<String, ByteArray> = withTimeout(45_000) {
        get(url) { response, current ->
            val body = response.body ?: throw IOException("The audio manifest is empty")
            current to body.byteStream().use { readBounded(it, 2 * 1024 * 1024) }
        }
    }
    suspend fun download(url: String, file: File, onProgress: (Long, Long) -> Unit): Long {
        file.parentFile?.mkdirs()
        var reported = file.takeIf { it.isFile }?.length() ?: 0L
        var reportedTotal = -1L
        var attempt = 0
        while (true) {
            try {
                return transfer(url, file) { downloaded, total ->
                    reported = maxOf(reported, downloaded)
                    if (total > 0) reportedTotal = maxOf(reportedTotal, total)
                    onProgress(reported, if (reportedTotal > 0) reportedTotal else total)
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: NativeAudioUnsupported) {
                throw error
            } catch (error: TransferFailure) {
                if (!error.retryable || attempt >= MAX_DOWNLOAD_RETRIES) throw error
                attempt++
                delay(retryDelay(attempt))
            } catch (error: IOException) {
                if (attempt >= MAX_DOWNLOAD_RETRIES) throw error
                attempt++
                delay(retryDelay(attempt))
            }
        }
    }

    private suspend fun transfer(url: String, file: File, report: (Long, Long) -> Unit): Long {
        var done = file.takeIf { it.isFile }?.length() ?: 0L
        var total = -1L
        val maximum = maximumBytes(file, done)
        if (done > maximum) throw TransferFailure("Free more storage to download this audiobook.")
        var slices = 0
        while (true) {
            val offset = done
        // Match the public player request profile used by AudibleApi/Libation.
        // https://github.com/rmcrackan/AudibleApi/blob/master/AudibleApi/Resources.cs#L10
        // These public headers carry no account credentials; live CDN acceptance is unverified.
        val headers = buildMap {
            if (offset > 0) put("Range", "bytes=$offset-")
            put("User-Agent", "com.audible.playersdk.player/3.96.1 (Linux;Android 14) AndroidXMedia3/1.3.0")
            put("Accept-Encoding", "identity")
        }
        var next: Long? = null
        var completed: Long? = null
        get(url, headers, allowCompleteRange = offset > 0) { response, _ ->
            if (response.code == 416) {
                val total = response.header("Content-Range")?.removePrefix("bytes */")?.toLongOrNull()
                if (total != offset || offset <= 0) throw TransferFailure("The native audio range is unavailable")
                report(offset, offset)
                completed = offset
                return@get Unit
            }
            val body = response.body ?: throw IOException("The audio download is empty")
            val append = response.code == 206
            val range = if (append) RANGE.matchEntire(response.header("Content-Range").orEmpty()) else null
            if (append && range == null) throw TransferFailure("The native audio range is invalid")
            if (append) {
                val start = range!!.groupValues[1].toLongOrNull()
                val end = range.groupValues[2].toLongOrNull()
                val complete = range.groupValues[3].toLongOrNull()
                if (start != offset || end == null || end < offset || complete == null || end >= complete ||
                    complete > maximum || (total > 0 && complete != total))
                    throw TransferFailure("The native audio range does not match (offset=$offset, start=$start, end=$end, total=$complete)")
                val expected = end - start + 1
                if (expected <= 0 || body.contentLength() >= 0 && body.contentLength() != expected)
                    throw TransferFailure("The native audio range length is invalid")
                total = complete
            } else {
                // A server may ignore Range. In that case the response is the complete file and
                // must replace the partial file, never append duplicate bytes.
                done = 0L
                total = body.contentLength().takeIf { it >= 0 } ?: -1L
                if (total > maximum) throw TransferFailure("Free more storage to download this audiobook.")
            }
            var received = 0L
            body.byteStream().use { input -> FileOutputStream(file, append).use { output ->
                val bytes = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(bytes)
                    if (count < 0) break
                    received += count
                    val current = done + count
                    if (current > maximum)
                        throw TransferFailure("Free more storage to download this audiobook.")
                    if (total > 0 && current > total)
                        throw TransferFailure("The native audio response exceeded its declared size.")
                    output.write(bytes, 0, count)
                    done = current
                    report(done, total)
                }
            } }
            if (append) {
                val end = range!!.groupValues[2].toLongOrNull()!!
                val expected = end - offset + 1
                if (received != expected) throw TransferFailure("The native audio range ended early")
                if (done >= total) {
                    if (done != total) throw IOException("The native audio download is incomplete")
                    report(done, total)
                    completed = done
                    return@get Unit
                }
                if (++slices > MAX_DOWNLOAD_SLICES || done <= offset)
                    throw IOException("The native audio range made no progress")
                next = done
            } else {
                if (done <= 0 || total > 0 && total != done) throw IOException("The audio download is incomplete")
                report(done, if (total > 0) total else done)
                completed = done
                return@get Unit
            }
        }
        completed?.let { return it }
            next ?: throw IOException("The native audio range made no progress")
        }
    }

    private fun maximumBytes(file: File, existing: Long): Long {
        val parent = file.parentFile ?: throw IOException("The audio download folder is unavailable")
        val free = parent.usableSpace
        val maximum = minOf(MAX_DOWNLOAD_BYTES, free + existing - SPACE_RESERVE)
        if (maximum <= 0) throw TransferFailure("Free more storage to download this audiobook.")
        return maximum
    }

    private fun retryDelay(attempt: Int) = 500L shl (attempt - 1)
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
