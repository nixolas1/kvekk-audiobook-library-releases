package app.mybooks.downloads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Failure with a user-presentable message that never contains the URL. */
internal class TransferFailure(message: String, val retryable: Boolean = false, cause: Throwable? = null, val httpStatus: Int? = null, val invalidContent: Boolean = false, val errorCode: TransferErrorCode? = null) :
    IOException(message, cause)

/**
 * Resumable HTTP file download into a `.part` file with a sidecar `.meta` holding the validators.
 *
 * Resume rules: a partial file is continued only if we stored a strong ETag or Last-Modified; the
 * request carries `Range` + `If-Range`. A `200` replaces the file from byte 0; a `206` must start at
 * exactly our offset, carry a matching Content-Range and unchanged validators. Anything else restarts
 * cleanly instead of appending foreign bytes. Redirects are followed manually so an https URL can
 * never be downgraded.
 */
internal class HttpDownloader(
    private val client: OkHttpClient = defaultClient(),
    private val allowCleartext: Boolean = false,
    private val maxAttempts: Int = 4,
    private val backoffMs: (attempt: Int) -> Long = { 2_000L shl (it - 1) },
    private val spaceReserve: Long = 64L * 1024 * 1024,
) {
    class Result(val file: File, val name: String, val mimeType: String, val bytes: Long)

    private class Meta(val etag: String?, val lastModified: String?, val total: Long) {
        val validator: String? get() = etag?.takeUnless { it.startsWith("W/") } ?: lastModified
    }

    private class Restart : Exception()

    suspend fun download(
        url: String,
        part: File,
        fallbackName: String,
        onProgress: (downloaded: Long, total: Long) -> Unit,
        onRetry: (String) -> Unit = {},
        transport: ScopedHttpTransport? = null,
    ): Result = withContext(Dispatchers.IO) {
        val parsed = url.toHttpUrlOrNull() ?: throw TransferFailure("The download address is not valid.")
        part.parentFile?.mkdirs()
        val metaFile = File(part.path + ".meta")
        var attempt = 1
        var restarts = 0
        while (true) {
            try {
                return@withContext transfer(parsed, part, metaFile, fallbackName, onProgress, transport)
            } catch (_: Restart) {
                if (++restarts > 2) throw TransferFailure("The server keeps changing the file; try again later.")
                part.delete(); metaFile.delete()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (!isRetryable(e) || attempt >= maxAttempts) throw describe(e)
                onRetry("Retrying after a network problem ($attempt/${maxAttempts - 1})")
                delay(backoffMs(attempt))
                attempt++
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    private suspend fun transfer(
        url: HttpUrl, part: File, metaFile: File, fallbackName: String,
        onProgress: (Long, Long) -> Unit,
        transport: ScopedHttpTransport? = null,
    ): Result {
        var have = if (part.isFile) part.length() else 0L
        val stored = readMeta(metaFile)
        var resumeFrom = 0L
        if (have > 0) {
            if (stored?.validator != null) resumeFrom = have else { part.delete(); have = 0 }
        }
        val headers = Headers.Builder().add("Accept-Encoding", "identity").apply {
            if (resumeFrom > 0) {
                add("Range", "bytes=$resumeFrom-")
                add("If-Range", stored!!.validator!!)
            }
        }.build()

        val scoped = transport?.let { it.validate(url.toString()); it.open(url.toString(), headers.names().associateWith { name -> headers[name].orEmpty() }) }
        val (response, call) = if (scoped == null) open(url, headers) else scoped.response to null
        return coroutineScope {
            var completedNormally = false
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    if (!completedNormally) {
                        if (call != null) call.cancel() else scoped?.cancel()
                    }
                }
            }
            try {
                response.use { r -> receive(r, url, part, metaFile, stored, resumeFrom, fallbackName, onProgress) }
                    .also { completedNormally = true }
            } finally {
                watcher.cancel()
            }
        }
    }

    private suspend fun receive(
        r: Response, url: HttpUrl, part: File, metaFile: File, stored: Meta?, resumeFrom: Long,
        fallbackName: String, onProgress: (Long, Long) -> Unit,
    ): Result {
        val append: Boolean
        val total: Long
        when (r.code) {
            200 -> {
                append = false
                total = r.header("Content-Length")?.toLongOrNull() ?: -1
            }
            206 -> {
                if (resumeFrom == 0L) throw TransferFailure("The server sent an unexpected partial response.", true)
                val cr = Regex("^bytes (\\d+)-(\\d+)/(\\d+|\\*)$").find(r.header("Content-Range").orEmpty())
                    ?: throw Restart()
                if (cr.groupValues[1].toLong() != resumeFrom) throw Restart()
                val etag = r.header("ETag")
                if (etag != null && stored?.etag != null && etag != stored.etag) throw Restart()
                val lm = r.header("Last-Modified")
                if (lm != null && stored?.lastModified != null && lm != stored.lastModified) throw Restart()
                append = true
                total = cr.groupValues[3].toLongOrNull() ?: -1
            }
            416 -> {
                // A matching length alone does not prove the remote file is unchanged.
                throw Restart()
            }
            408, 429, in 500..599 -> throw TransferFailure("The server is busy or unavailable (HTTP ${r.code}).", true)
            401, 403 -> throw TransferFailure("The server refused access (HTTP ${r.code}). The link may have expired.", httpStatus = r.code)
            404, 410 -> throw TransferFailure("The file is no longer available (HTTP ${r.code}).")
            else -> throw TransferFailure("Unexpected server response (HTTP ${r.code}).")
        }

        val enc = r.header("Content-Encoding")
        if (enc != null && !enc.equals("identity", ignoreCase = true)) {
            throw TransferFailure("The server compressed the file in transit, which is not supported.")
        }
        val ctype = r.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (ctype.startsWith("text/") || ctype.contains("json") || ctype.contains("xml")) {
            throw TransferFailure("The server returned a web page instead of an audio file.", invalidContent = true)
        }
        if (total > 0) {
            val need = total - (if (append) resumeFrom else 0L) + spaceReserve
            if ((part.parentFile?.usableSpace ?: Long.MAX_VALUE) < need) {
                throw TransferFailure("Not enough free storage on the device for this download.")
            }
        }
        writeMeta(metaFile, Meta(r.header("ETag"), r.header("Last-Modified"), total))

        val body = r.body ?: throw TransferFailure("The server sent no data.", true)
        val job = currentCoroutineContext().job
        var done = if (append) resumeFrom else 0L
        var lastReport = 0L
        FileOutputStream(part, append).use { out ->
            val buf = ByteArray(64 * 1024)
            body.byteStream().use { input ->
                while (true) {
                    job.ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    val now = System.nanoTime()
                    if (now - lastReport > 250_000_000L) {
                        lastReport = now
                        onProgress(done, total)
                    }
                }
            }
            out.flush()
            out.fd.sync()
        }
        if (total > 0 && done != total) {
            throw TransferFailure("The connection ended before the file was complete.", true)
        }
        onProgress(done, if (total > 0) total else done)
        return finish(part, url, r, fallbackName, done)
    }

    private fun finish(part: File, url: HttpUrl, r: Response, fallbackName: String, size: Long): Result {
        if (part.length() != size || size == 0L) throw TransferFailure("The downloaded file is empty or incomplete.", true)
        val sniffed = FileNames.sniff(part)
            ?: throw TransferFailure(
                "The download is not a recognised audio file (MP3, M4A/M4B, AAC, Ogg, Opus, FLAC or WAV). " +
                    "Archives such as ZIP are not supported.", invalidContent = true,
            )
        var name = FileNames.fromContentDisposition(r.header("Content-Disposition"))
            ?: url.pathSegments.lastOrNull { it.isNotEmpty() }?.let { FileNames.sanitize(decodeSegment(it)) }
            ?: FileNames.sanitize(fallbackName)
        val ext = FileNames.extension(name)
        name = when {
            ext !in FileNames.audioExtensions -> "${name.trimEnd('.')}.${sniffed.extension}"
            FileNames.mimeForExtension(ext) != sniffed.mimeType -> "${name.substringBeforeLast('.')}.${sniffed.extension}"
            else -> name
        }
        return Result(part, name, sniffed.mimeType, size)
    }

    private fun decodeSegment(s: String) =
        runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

    private suspend fun open(start: HttpUrl, headers: Headers): Pair<Response, Call> {
        var current = start
        repeat(MAX_REDIRECTS + 1) {
            if (!allowCleartext && UrlRules.httpsUrl(current.toString()) == null) {
                throw TransferFailure("The server returned an insecure or invalid download address.")
            }
            TransferAvailability.problem(current.toString(), TransferKind.HTTP)?.let { throw TransferFailure(it) }
            val call = client.newCall(Request.Builder().url(current).headers(headers).build())
            val resp = call.await()
            if (!resp.isRedirect) return resp to call
            val next = resp.header("Location")?.let { resp.request.url.resolve(it) }
            resp.close()
            if (next == null || !(next.isHttps || (allowCleartext && next.scheme == "http"))) {
                throw TransferFailure("The server redirected to an insecure or invalid address.")
            }
            current = next
        }
        throw TransferFailure("Too many redirects.")
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
    }

    private fun isRetryable(e: IOException): Boolean = when (e) {
        is TransferFailure -> e.retryable
        is SSLException -> false
        else -> true
    }

    private fun describe(e: IOException): TransferFailure = when (e) {
        is TransferFailure -> e
        is UnknownHostException -> TransferFailure("The server could not be found. Check the network connection.", cause = e)
        is SocketTimeoutException -> TransferFailure("The connection timed out.", cause = e)
        is SSLException -> TransferFailure("A secure connection could not be established.", cause = e)
        else -> if (e.message?.contains("ENOSPC") == true) {
            TransferFailure("The device is out of storage space.", cause = e)
        } else {
            TransferFailure("Network error while downloading.", cause = e)
        }
    }

    private fun readMeta(f: File): Meta? = try {
        if (!f.isFile) null else JSONObject(f.readText()).let {
            Meta(it.optString("etag").ifEmpty { null }, it.optString("lm").ifEmpty { null }, it.optLong("total", -1))
        }
    } catch (_: Exception) {
        null
    }

    private fun writeMeta(f: File, m: Meta) {
        val tmp = File(f.path + ".tmp")
        tmp.writeText(JSONObject().put("etag", m.etag ?: "").put("lm", m.lastModified ?: "").put("total", m.total).toString())
        if (!tmp.renameTo(f)) {
            f.delete(); tmp.renameTo(f)
        }
    }

    companion object {
        private const val MAX_REDIRECTS = 5

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false)
            .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
