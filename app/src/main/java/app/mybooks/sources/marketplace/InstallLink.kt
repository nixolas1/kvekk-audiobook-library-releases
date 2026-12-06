package app.mybooks.sources.marketplace

import app.mybooks.sources.SourceException
import app.mybooks.sources.UrlPolicy
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

sealed interface InstallLinkResult {
    /** [url] is a validated public https URL (repository, catalog or plugin file); nothing was fetched. */
    data class Valid(val url: String) : InstallLinkResult
    data class Invalid(val reason: String) : InstallLinkResult
}

/**
 * Parses `myaudiobooks://install?url=<percent-encoded https URL>` and plain pasted URLs.
 * A link only names what to preview; it never fetches or installs, and the host catalog is never
 * treated as official: that label belongs solely to the bundled catalog.
 */
object InstallLink {
    const val SCHEME = "myaudiobooks"
    const val HOST = "install"
    const val MAX_LINK_LENGTH = 2048

    /** Accepts an install deep link or a bare URL typed/pasted by the user. */
    fun resolve(input: String?): InstallLinkResult {
        val text = input?.trim().orEmpty()
        if (text.isEmpty()) return InstallLinkResult.Invalid("Enter a public https URL.")
        return if (text.startsWith("$SCHEME:", ignoreCase = true)) parse(text) else validateUrl(text)
    }

    /** Parses only the install deep link form. */
    fun parse(link: String?): InstallLinkResult {
        if (link.isNullOrBlank()) return InstallLinkResult.Invalid("This install link is empty.")
        if (link.length > MAX_LINK_LENGTH) return InstallLinkResult.Invalid("This install link is too long.")
        val uri = try { URI(link) } catch (_: URISyntaxException) {
            return InstallLinkResult.Invalid("This install link is not valid.")
        }
        if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return InstallLinkResult.Invalid("This is not a Kvekk install link.")
        if (!HOST.equals(uri.host, ignoreCase = true) || uri.userInfo != null || uri.port != -1) {
            return InstallLinkResult.Invalid("This is not a Kvekk install link.")
        }
        if (!uri.rawPath.isNullOrEmpty() && uri.rawPath != "/") return InstallLinkResult.Invalid("This is not a Kvekk install link.")
        val query = uri.rawQuery ?: return InstallLinkResult.Invalid("This install link has no url to preview.")
        val values = ArrayList<String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val key = pair.substringBefore('=')
            val value = if ('=' in pair) pair.substringAfter('=') else ""
            val name = try { decode(key) } catch (_: IllegalArgumentException) { return InstallLinkResult.Invalid("This install link is not valid.") }
            if (name == "url") values += value
        }
        if (values.isEmpty()) return InstallLinkResult.Invalid("This install link has no url to preview.")
        if (values.size > 1) return InstallLinkResult.Invalid("This install link has more than one url.")
        val decoded = try { decode(values.single()) } catch (_: IllegalArgumentException) {
            return InstallLinkResult.Invalid("This install link has a badly encoded url.")
        }
        return validateUrl(decoded)
    }

    private fun validateUrl(raw: String): InstallLinkResult {
        val url = raw.trim()
        if (url.isEmpty()) return InstallLinkResult.Invalid("This install link has no url to preview.")
        if (url.length > MAX_LINK_LENGTH) return InstallLinkResult.Invalid("That URL is too long.")
        return try {
            UrlPolicy.requireHttps(url, "URL")
            Marketplace.catalogUrl(url)
            InstallLinkResult.Valid(url)
        } catch (e: SourceException.InvalidPackage) {
            InstallLinkResult.Invalid("Use a public https URL: ${e.reason}.")
        } catch (e: IllegalArgumentException) {
            InstallLinkResult.Invalid(e.message?.takeIf { it.length < 120 } ?: "Use a public GitHub repository, catalog JSON, or plugin file.")
        } catch (e: IllegalStateException) {
            InstallLinkResult.Invalid(e.message?.takeIf { it.length < 120 } ?: "Use a public GitHub repository, catalog JSON, or plugin file.")
        }
    }

    /** Query pairs use percent-encoding; a literal '+' stays a plus in URLs. */
    private fun decode(s: String) = URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
}
