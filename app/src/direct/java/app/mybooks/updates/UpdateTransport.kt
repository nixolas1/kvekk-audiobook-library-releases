package app.mybooks.updates

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Anonymous, bounded GETs; no provider/account client, credentials, redirects or logging interceptor. */
internal object UpdateTransport {
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS).build()
    }
    private const val MAX_BYTES = 32_768L
    internal data class Reply(val status: Int, val body: String, val location: String?)

    suspend fun fetch(
        startUrl: String = UpdatePolicy.MANIFEST_URL,
        request: suspend (String) -> Reply = ::get,
    ): UpdateResponse {
        var url = startUrl
        repeat(5) {
            val response = request(url)
            if (response.status !in listOf(301, 302, 303, 307, 308)) return UpdateResponse(response.status, response.body)
            val target = response.location ?: throw InvalidUpdateResponse()
            val resolved = Request.Builder().url(url).build().url.resolve(target)?.toString() ?: throw InvalidUpdateResponse()
            if (!UpdatePolicy.allowsManifestRedirect(resolved)) throw InvalidUpdateResponse()
            url = resolved
        }
        throw InvalidUpdateResponse()
    }

    suspend fun releaseNotes(manifest: UpdateManifest): String {
        if (manifest.releaseNotes.isNotBlank()) return manifest.releaseNotes
        val repository = UpdatePolicy.repositoryOf(manifest) ?: return ""
        return try {
            val reply = get("https://api.github.com/repos/$repository/releases/tags/v${manifest.versionName}")
            if (reply.status == 200) releaseNotesFromTag(reply.body, manifest) else ""
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: IOException) { "" }
        catch (_: InvalidUpdateResponse) { "" }
    }

    private suspend fun get(url: String): Reply = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(Request.Builder().url(url).header("Accept", "application/json")
            .header("User-Agent", "Kvekk-Android-UpdateCheck").build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                // OkHttp invokes this on its worker thread, including the bounded body read.
                val result = runCatching {
                    response.use {
                        val text = if (it.code == 200) {
                            val body = it.body ?: throw InvalidUpdateResponse()
                            if (body.contentLength() > MAX_BYTES) throw InvalidUpdateResponse()
                            val source = body.source()
                            source.request(MAX_BYTES + 1)
                            if (source.buffer.size > MAX_BYTES) throw InvalidUpdateResponse()
                            source.readUtf8()
                        } else ""
                        Reply(it.code, text, it.header("Location"))
                    }
                }
                if (continuation.isActive) result.fold({ continuation.resume(it) }, { continuation.resumeWithException(it) })
            }
        })
    }
}
