package app.mybooks.downloads

import okhttp3.Response

/** Ephemeral trusted-native transport. Policy, credentials and redirects remain adapter owned. */
interface ScopedHttpTransport {
    fun validate(url: String)
    suspend fun open(url: String, headers: Map<String, String>): ScopedHttpResponse
}

/** Cancellation stops the underlying call without racing a buffered body close. Caller owns close. */
class ScopedHttpResponse(val response: Response, private val cancelCall: () -> Unit) : AutoCloseable {
    fun cancel() = cancelCall()
    override fun close() = response.close()
    override fun toString() = "ScopedHttpResponse(redacted)"
}
