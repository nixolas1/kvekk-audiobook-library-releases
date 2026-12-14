package app.mybooks.companion

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

open class CompanionDownloader(
    client: OkHttpClient,
    private val maxBytes: Long = 256L * 1024 * 1024,
    private val timeoutMillis: Long = 5 * 60_000L,
) {
    init { require(maxBytes >= 2 && timeoutMillis > 0) }

    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .readTimeout(30, TimeUnit.SECONDS).build()

    /** Streams [url] to [into]. A dropped or stalled connection is resumed from the partial file (HTTP Range) up to [MAX_RETRIES] times. */
    open suspend fun download(url: HttpUrl, referer: HttpUrl?, into: File, onProgress: (bytes: Long, total: Long?) -> Unit) = withContext(Dispatchers.IO) {
        into.parentFile?.mkdirs()
        val part = File(into.parentFile, "${into.name}.part")
        var retries = 0
        try {
            part.delete()
            withTimeoutOrNull(timeoutMillis) {
                while (true) {
                    try {
                        transfer(url, referer, part, part.length().takeIf { it > 0 }, onProgress)
                        break
                    } catch (e: IOException) {
                        currentCoroutineContext().ensureActive()
                        if (e is CompanionDownloadException || retries >= MAX_RETRIES) throw e
                        retries++
                        delay(1_000L shl (retries - 1))
                    }
                }
            } ?: throw CompanionDownloadException("Companion download timed out")
            currentCoroutineContext().ensureActive()
            if (!part.renameTo(into)) throw IOException("Cannot save companion EPUB")
        } finally { part.delete() }
    }

    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
    private suspend fun transfer(url: HttpUrl, referer: HttpUrl?, part: File, resumeFrom: Long?, onProgress: (Long, Long?) -> Unit) {
        var current = url
        repeat(6) {
            val request = companionRequest(current, referer).newBuilder().apply { if (resumeFrom != null) header("Range", "bytes=$resumeFrom-") }.build()
            val call = client.newCall(request)
            val cancellation = currentCoroutineContext().job.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause -> if (cause != null) call.cancel() }
            try {
                companionResponse(call).use { response ->
                    if (response.code in redirectCodes) {
                        val next = current.resolve(response.header("Location") ?: throw CompanionDownloadException("Missing redirect location"))
                            ?: throw CompanionDownloadException("Invalid redirect")
                        // LibGen answers get.php with a redirect onto rotating CDN hosts (e.g. cdn3.booksdl.lc).
                        companionRedirectProblem(next)?.let { throw CompanionDownloadException(it) }
                        current = next
                        return@use
                    }
                    if (response.code == 416 && resumeFrom != null) {
                        val length = response.header("Content-Range")?.let { Regex("bytes \\*/([0-9]+)").matchEntire(it)?.groupValues?.get(1)?.toLongOrNull() }
                        if (length == resumeFrom) return
                        throw CompanionDownloadException("Invalid completed download range")
                    }
                    if (!response.isSuccessful) throw CompanionDownloadException("Companion download HTTP ${response.code}")
                    val body = response.body ?: throw CompanionDownloadException("Empty companion download")
                    val appending = response.code == 206 && resumeFrom != null
                    if (response.code == 206) {
                        val range = response.header("Content-Range")?.let { Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(it) }
                            ?: throw CompanionDownloadException("Missing or invalid download range")
                        val start = range.groupValues[1].toLongOrNull()
                        val end = range.groupValues[2].toLongOrNull()
                        val length = range.groupValues[3].toLongOrNull()
                        if (resumeFrom == null || start != resumeFrom || end == null || length == null || end < start || end >= length ||
                            (body.contentLength() >= 0 && body.contentLength() != end - start + 1)) {
                            throw CompanionDownloadException("Unexpected download range")
                        }
                    }
                    var bytes = if (appending) requireNotNull(resumeFrom) else 0L
                    val total = if (appending) {
                        response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()?.takeIf { it > 0 }
                            ?: body.contentLength().takeIf { it >= 0 }?.plus(bytes)
                    } else body.contentLength().takeIf { it >= 0 }
                    if (body.contentLength() > maxBytes - bytes || (total != null && total > maxBytes)) {
                        throw CompanionDownloadException("Companion EPUB is too large")
                    }
                    body.byteStream().use { input ->
                        if (!appending) {
                            val first = input.read()
                            val second = input.read()
                            if (first != 'P'.code || second != 'K'.code) throw CompanionDownloadException("Downloaded companion is not a ZIP/EPUB")
                            localWrite { FileOutputStream(part, false).use { it.write(first); it.write(second) } }
                            bytes = 2
                        }
                        onProgress(bytes, total)
                        val output = localWrite { FileOutputStream(part, true) }
                        try {
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (count > maxBytes - bytes || (total != null && count > total - bytes)) {
                                    throw CompanionDownloadException("Companion EPUB exceeds the download limit")
                                }
                                localWrite { output.write(buffer, 0, count) }
                                bytes += count
                                onProgress(bytes, total)
                            }
                        } finally { localWrite { output.close() } }
                    }
                    if (total != null && bytes != total) throw IOException("Incomplete companion download")
                    return
                }
            } finally { cancellation.dispose() }
        }
        throw CompanionDownloadException("Too many download redirects")
    }

    // Only network I/O may trigger Range retries.
    private inline fun <T> localWrite(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw CompanionDownloadException("Cannot write companion EPUB").apply { initCause(e) }
    }

    private companion object { const val MAX_RETRIES = 4 }
}

/** Download redirects may leave the mirror for a CDN, but only for a plain public https host without credentials. */
internal fun companionRedirectProblem(next: HttpUrl): String? = when {
    !next.isHttps || next.port != 443 -> "Companion download redirect must use https"
    next.username.isNotEmpty() || next.password.isNotEmpty() -> "Companion download redirect must not carry credentials"
    app.mybooks.sources.UrlPolicy.domainProblem(next.host) != null -> "Companion download redirect host is not a public name"
    else -> null
}

internal fun File.companionMd5(): String {
    val digest = MessageDigest.getInstance("MD5")
    inputStream().use { input ->
        DigestInputStream(input, digest).use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (stream.read(buffer) >= 0) Unit
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
