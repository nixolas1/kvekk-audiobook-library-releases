package app.mybooks.sources.audiobookshelf

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Credentials are restricted to one approved origin and reverse-proxy prefix. No DNS LAN guesses. */
class AudiobookshelfUrlPolicy(baseUrl: String, val allowPrivateHttp: Boolean = false) {
    val baseUrl: HttpUrl
    init {
        val u = baseUrl.trim().toHttpUrlOrNull() ?: throw IllegalArgumentException("Enter a valid server URL")
        require(u.username.isEmpty() && u.password.isEmpty() && u.query == null && u.fragment == null) { "Server URL cannot contain credentials, query or fragment" }
        require(u.isHttps || (allowPrivateHttp && isPrivateLiteral(u.host))) { "Use HTTPS, or explicitly allow a private LAN HTTP server" }
        require(!u.encodedPath.contains(Regex("(?i)%2f|%5c|%2e"))) { "Invalid server path" }
        this.baseUrl = if (u.encodedPath.endsWith('/')) u else u.newBuilder().addPathSegment("").build()
    }
    fun endpoint(vararg segments: String): HttpUrl = baseUrl.newBuilder().apply {
        segments.forEach { require(it.isNotEmpty() && it != "." && it != ".." && '/' !in it && '\\' !in it); addPathSegment(it) }
    }.build()
    fun resolve(reference: String): HttpUrl {
        require(reference.none { it.isISOControl() } && '\\' !in reference) { "Invalid server reference" }
        val url = if (reference.startsWith("http://") || reference.startsWith("https://") || reference.startsWith("//")) baseUrl.resolve(reference)
        else {
            // Server responses often use /api even when installed behind a proxy prefix.
            val relative = reference.removePrefix("/")
            val prefix = baseUrl.encodedPath.trim('/')
            if (prefix.isNotEmpty() && relative.startsWith("$prefix/")) baseUrl.resolve("/" + relative)
            else baseUrl.resolve(relative)
        } ?: throw IllegalArgumentException("Invalid server reference")
        return check(url)
    }
    fun check(url: HttpUrl): HttpUrl {
        require(url.scheme == baseUrl.scheme && url.host == baseUrl.host && url.port == baseUrl.port && url.username.isEmpty() && url.password.isEmpty() && url.fragment == null && url.encodedPath.startsWith(baseUrl.encodedPath)) { "Server reference leaves approved connection" }
        require(!url.encodedPath.contains(Regex("(?i)%2f|%5c|%2e"))) { "Invalid server path" }
        require(url.queryParameterNames.none { it.lowercase() in setOf("token", "access_token", "apikey", "api_key", "refresh_token") }) { "Credential-bearing URLs are not supported" }
        return url
    }
    companion object {
        fun isPrivateLiteral(host: String): Boolean {
            val p = host.split('.').mapNotNull { it.toIntOrNull()?.takeIf { n -> n in 0..255 } }
            return p.size == 4 && host.count { it == '.' } == 3 && (host == "127.0.0.1" || p[0] == 10 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168))
        }
    }
}
