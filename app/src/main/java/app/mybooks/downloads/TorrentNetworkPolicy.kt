package app.mybooks.downloads

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.net.URLEncoder

/** Public tracker policy shared by source parsers and the final native-engine boundary. */
object TorrentNetworkPolicy {
    private val localSuffixes = listOf(".local", ".localhost", ".internal", ".lan", ".home", ".onion", ".arpa", ".test", ".invalid")
    fun trackerUrlOrNull(raw: String): String? {
        if (raw.length !in 1..512 || raw.any { it.isWhitespace() || it.isISOControl() }) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() !in setOf("https", "http", "udp") || uri.rawUserInfo != null || uri.fragment != null) return null
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
        if (host.length > 253 || !host.contains('.') || ':' in host || host.split('.').all { label -> label.all { it.isDigit() } ||
                label.startsWith("0x") && label.drop(2).isNotEmpty() && label.drop(2).all { it in '0'..'9' || it in 'a'..'f' } } ||
            localSuffixes.any { host.endsWith(it) } || host == "localhost" ||
            host.split('.').any { it.isEmpty() || it.length > 63 || !it.all { c -> c.isLetterOrDigit() || c == '-' } }) return null
        if (uri.port != -1 && uri.port !in 1..65535) return null
        return raw
    }

    /** Only explicitly supported magnet fields survive, including when restoring old jobs. */
    internal fun sanitizedMagnet(raw: String): String? {
        val hash = UrlRules.magnetHash(raw) ?: return null
        val parsed = ("https://magnet.invalid/?" + raw.substring(8)).toHttpUrlOrNull() ?: return null
        fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        return buildString {
            append("magnet:?xt=urn:btih:").append(hash)
            parsed.queryParameter("dn")?.take(200)?.filterNot { it.isISOControl() }?.takeIf { it.isNotBlank() }?.let {
                append("&dn=").append(encode(it))
            }
            parsed.queryParameterValues("tr").asSequence().filterNotNull().mapNotNull(::trackerUrlOrNull).distinct().take(16).forEach {
                append("&tr=").append(encode(it))
            }
        }
    }

    // Applied by native libtorrent after DNS resolution, including trackers/web seeds.
    internal val blockedRanges = listOf(
        "0.0.0.0" to "0.255.255.255", "10.0.0.0" to "10.255.255.255",
        "100.64.0.0" to "100.127.255.255", "127.0.0.0" to "127.255.255.255",
        "169.254.0.0" to "169.254.255.255", "172.16.0.0" to "172.31.255.255",
        "192.0.0.0" to "192.0.0.255", "192.168.0.0" to "192.168.255.255",
        "192.0.2.0" to "192.0.2.255", "192.88.99.0" to "192.88.99.255",
        "198.18.0.0" to "198.19.255.255", "198.51.100.0" to "198.51.100.255",
        "203.0.113.0" to "203.0.113.255", "224.0.0.0" to "255.255.255.255",
        "::" to "1fff:ffff:ffff:ffff:ffff:ffff:ffff:ffff",
        "4000::" to "ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff",
        "2001::" to "2001:0:ffff:ffff:ffff:ffff:ffff:ffff",
        "2001:db8::" to "2001:db8:ffff:ffff:ffff:ffff:ffff:ffff",
        "2002::" to "2002:ffff:ffff:ffff:ffff:ffff:ffff:ffff",
    )
}
