package app.mybooks.sources.marketplace

import app.mybooks.sources.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.security.MessageDigest

/** A catalog and its packages can be served unchanged from GitHub Pages or raw GitHub. */
data class MarketplaceEntry(
    val id: String, val name: String, val description: String, val version: String,
    val kind: String, val tags: List<String>, val packageUrl: String, val sha256: String,
)
data class MarketplaceCatalog(val name: String, val entries: List<MarketplaceEntry>)

class Marketplace(private val fetcher: HttpFetcher = OkHttpFetcher()) {
    suspend fun catalog(input: String): MarketplaceCatalog {
        val url = catalogUrl(input)
        val body = fetcher.get(url, setOf(url.toHttpUrl().host)).requireOk()
        return parse(body, url)
    }

    suspend fun packageJson(entry: MarketplaceEntry): String {
        val url = UrlPolicy.requireHttps(entry.packageUrl, "package URL")
        val body = fetcher.get(url.toString(), setOf(url.host)).requireOk()
        verify(body, entry)
        return body
    }

    companion object {
        const val INDEX = "marketplace.json"
        private val idPattern = Regex("[a-z0-9][a-z0-9._-]{2,63}")
        private val hashPattern = Regex("[a-f0-9]{64}")
        /** Bare GitHub repositories use main; blob URLs preserve the explicit branch/path. */
        fun catalogUrl(input: String): String {
            val url = UrlPolicy.requireHttps(input.trim(), "catalog URL")
            if (url.host != "github.com") {
                val path = url.encodedPath
                return if (url.query == null && (path.endsWith('/') || (url.host.endsWith(".github.io") && '.' !in path.substringAfterLast('/'))))
                    url.newBuilder().encodedPath(path.trimEnd('/') + "/$INDEX").build().toString() else url.toString()
            }
            require(url.query == null) { "Use a GitHub repository or file URL without a query." }
            val p = url.pathSegments.filter { it.isNotEmpty() }
            require(p.size >= 2) { "Include the GitHub repository name." }
            val repo = p[1].removeSuffix(".git")
            val path = when {
                p.size == 2 -> "main/$INDEX"
                p.size >= 5 && p[2] == "blob" -> p.drop(3).joinToString("/")
                p.size >= 4 && p[2] == "tree" -> p.drop(3).joinToString("/") + "/$INDEX"
                else -> error("Use a GitHub repository, tree, or catalog file URL.")
            }
            return "https://raw.githubusercontent.com/${p[0]}/$repo/$path"
        }

        fun parse(body: String, baseUrl: String): MarketplaceCatalog {
            require(body.toByteArray().size <= 256 * 1024) { "Catalog is too large." }
            val root = app.mybooks.sources.SourceJson.parse(body).jsonObject
            require(root["catalogVersion"]?.jsonPrimitive?.intOrNull == 1) { "Unsupported marketplace catalog version." }
            val raw = root["plugins"] as? JsonArray ?: error("Catalog has no plugins.")
            require(raw.size <= 200) { "Catalog contains too many plugins." }
            val base = UrlPolicy.requireHttps(baseUrl, "catalog URL")
            val entries = raw.map { element ->
                val o = element.jsonObject
                fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val id = str("id")
                require(idPattern.matches(id)) { "Invalid plugin id." }
                val ref = str("package")
                require(ref.isNotBlank()) { "Missing plugin package." }
                val url = base.resolve(ref) ?: error("Invalid package URL.")
                UrlPolicy.requireAllowedHttps(url.toString(), setOf(base.host), "package URL")
                val sha = str("sha256").lowercase()
                require(hashPattern.matches(sha)) { "Plugin packages need a SHA-256 checksum." }
                val name = TextSanitizer.line(str("name"), 60)
                val version = str("version")
                require(name.isNotBlank() && version.matches(Regex("[0-9A-Za-z][0-9A-Za-z.+-]{0,31}"))) { "Missing plugin name or version." }
                MarketplaceEntry(id, name, TextSanitizer.line(str("description"), 500), version,
                    TextSanitizer.line(str("kind"), 60),
                    (o["tags"] as? JsonArray).orEmpty().map { TextSanitizer.line(it.jsonPrimitive.content, 40) }.take(12), url.toString(), sha)
            }
            require(entries.map { it.id }.distinct().size == entries.size) { "Catalog contains duplicate plugin ids." }
            return MarketplaceCatalog(TextSanitizer.line(root["name"]?.jsonPrimitive?.contentOrNull, 80).ifBlank { "Source marketplace" }, entries)
        }

        fun verify(json: String, entry: MarketplaceEntry) {
            require(json.toByteArray().size <= SourcePackage.MAX_PACKAGE_BYTES) { "Plugin package is too large." }
            val actual = MessageDigest.getInstance("SHA-256").digest(json.toByteArray()).joinToString("") { "%02x".format(it) }
            require(actual == entry.sha256) { "Package checksum changed. Refresh the catalog before installing." }
            val root = app.mybooks.sources.SourceJson.parse(json).jsonObject
            require(root["id"]?.jsonPrimitive?.content == entry.id && root["version"]?.jsonPrimitive?.content == entry.version) { "Package does not match its marketplace listing." }
        }
    }
}
