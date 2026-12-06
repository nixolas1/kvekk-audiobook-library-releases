package app.mybooks.downloads

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Validation of source references before any network or native code sees them. */
internal object UrlRules {
    private const val MAX_LEN = 4096
    private val ipv4 = Regex("^[0-9.]+$")
    /** `sourceId:bookId`: opaque, so it can never be (or hide) a URL: no slashes, no whitespace. */
    private val SET_REFERENCE = Regex("[a-z0-9._-]{1,64}:[A-Za-z0-9._~=+-]{1,200}")
    private val blockedSuffixes = listOf(".local", ".localhost", ".internal", ".lan", ".home", ".onion", ".arpa")

    /** https only, no credentials, no IP literals or local names. Returns null if unacceptable. */
    fun httpsUrl(raw: String): HttpUrl? {
        if (raw.length > MAX_LEN || raw.any { it.isWhitespace() || it.isISOControl() }) return null
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        val host = url.host
        if (!host.contains('.') || host == "localhost" || ':' in host || ipv4.matches(host) || blockedSuffixes.any { host.endsWith(it) }) return null
        return url
    }

    /** Accepts `magnet:?xt=urn:btih:<40 hex | 32 base32>`; returns the lowercase/uppercase hash or null. */
    fun magnetHash(raw: String): String? {
        if (raw.length > MAX_LEN || !raw.startsWith("magnet:?", ignoreCase = true)) return null
        if (raw.any { it.isWhitespace() || it.isISOControl() }) return null
        val url = ("http://m/?" + raw.substring(8)).toHttpUrlOrNull() ?: return null
        val xt = url.queryParameterValues("xt").firstOrNull { it?.startsWith("urn:btih:", true) == true } ?: return null
        val h = xt.substring(9)
        return when {
            Regex("^[0-9a-fA-F]{40}$").matches(h) -> h.lowercase()
            Regex("^[A-Za-z2-7]{32}$").matches(h) -> h.uppercase()
            else -> null
        }
    }

    /** Returns an error message for an unusable (source, kind) pair, or null when it is acceptable. */
    fun problem(source: String, kind: TransferKind): String? = when (kind) {
        TransferKind.UPLOAD -> if (source.matches(Regex("abs-upload:[a-f0-9-]{36}"))) null else "Invalid upload reference."
        TransferKind.SOULSEEK -> if (source.matches(Regex("soulseek:[a-f0-9]{16,64}"))) null else "This audiobook has no valid Soulseek reference."
        TransferKind.LIBBY -> if (LibbyReference.decode(source) != null) null else "This audiobook has no valid Libby loan reference."
        TransferKind.AAXC -> if (source.matches(Regex("[a-z0-9._-]{1,64}:[A-Za-z0-9._-]{1,128}"))) null else "This audiobook has no valid source reference."
        TransferKind.HTTP_SET -> if (source.matches(SET_REFERENCE)) null else "This audiobook has no valid source reference."
        TransferKind.OFFLINE_DRM -> if (source.matches(SET_REFERENCE)) null else "This audiobook has no valid source reference."
        TransferKind.TORRENT, TransferKind.TORBOX -> if (magnetHash(source) == null) {
            "Only magnet links with a valid info-hash are supported (.torrent files are not)."
        } else null
        else -> if (httpsUrl(source) == null) "The source must be a plain https:// URL." else null
    }
}
