package app.mybooks.updates

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Public release metadata; versionCode, rather than a display-name ordering, determines upgrades. */
@Serializable
internal data class UpdateManifest(
    val schemaVersion: Int,
    val packageName: String,
    val versionCode: Int,
    val versionName: String,
    val releaseUrl: String,
    val apkUrl: String,
    val releaseNotes: String = "",
    val artifacts: List<UpdateArtifact> = emptyList(),
)

@Serializable
internal data class UpdateArtifact(val abi: String, val url: String, val sha256: String, val size: Long)

internal fun UpdateManifest.artifact(abis: List<String>): UpdateArtifact? =
    artifacts.firstOrNull { it.abi == "arm64-v8a" && "arm64-v8a" in abis }
        ?: artifacts.firstOrNull { it.abi == "universal" }

internal sealed interface UpdateResult {
    data class Available(val manifest: UpdateManifest) : UpdateResult
    data object Current : UpdateResult
    data object NotPublished : UpdateResult
    data object NetworkError : UpdateResult
    data object RateLimited : UpdateResult
    data object InvalidRelease : UpdateResult
    data object ServiceError : UpdateResult
}

internal object UpdatePolicy {
    const val MAX_APK_BYTES = 512L * 1024 * 1024
    const val RELEASE_REPOSITORY = "nixolas1/kvekk-audiobook-library-releases"
    const val FUTURE_REPOSITORY = "nixolas1/kvekk-audiobook-library-app"
    const val MANIFEST_URL = "https://github.com/$RELEASE_REPOSITORY/releases/latest/download/update.json"
    private val repositories = setOf(RELEASE_REPOSITORY, FUTURE_REPOSITORY)
    private fun releaseBase(repository: String) = "https://github.com/$repository/releases/"
    private val json = Json { ignoreUnknownKeys = true }
    private val safeTag = Regex("v[0-9A-Za-z][0-9A-Za-z.+_-]{0,63}")
    private val safeVersion = Regex("[0-9A-Za-z][0-9A-Za-z.+_-]{0,31}")

    fun repositoryOf(manifest: UpdateManifest): String? =
        repositories.firstOrNull { repo -> manifest.releaseUrl.startsWith(releaseBase(repo) + "tag/") }

    private fun allowedApkUrls(base: String, tag: String, abi: String): Set<String> = when (abi) {
        "universal" -> setOf(
            base + "download/$tag/Kvekk-$tag.apk",
            base + "download/$tag/kvekk-universal.apk",
            base + "download/$tag/Kvekk-universal.apk",
        )
        "arm64-v8a" -> setOf(
            base + "download/$tag/Kvekk-$tag-arm64-v8a.apk",
            base + "download/$tag/kvekk-arm64-v8a.apk",
            base + "download/$tag/Kvekk-arm64-v8a.apk",
        )
        else -> emptySet()
    }

    fun select(body: String, installedCode: Int): UpdateResult {
        val manifest = runCatching { json.decodeFromString<UpdateManifest>(body) }.getOrNull()
            ?: return UpdateResult.InvalidRelease
        if (manifest.schemaVersion != 1 || manifest.packageName != "no.nixo.kvekk" || manifest.versionCode <= 0 ||
            !safeVersion.matches(manifest.versionName)) return UpdateResult.InvalidRelease
        val tag = "v${manifest.versionName}"
        val repo = repositoryOf(manifest) ?: return UpdateResult.InvalidRelease
        val base = releaseBase(repo)
        if (!safeTag.matches(tag) || manifest.releaseUrl != base + "tag/" + tag ||
            manifest.apkUrl !in allowedApkUrls(base, tag, "universal")) return UpdateResult.InvalidRelease
        if (manifest.artifacts.map { it.abi }.distinct().size != manifest.artifacts.size || manifest.artifacts.any {
                it.abi !in setOf("universal", "arm64-v8a") || it.size !in 1..MAX_APK_BYTES ||
                    !Regex("[0-9a-f]{64}").matches(it.sha256) ||
                    it.url !in allowedApkUrls(base, tag, it.abi)
            }) return UpdateResult.InvalidRelease
        return if (manifest.versionCode > installedCode) UpdateResult.Available(manifest) else UpdateResult.Current
    }

    /** Only the pinned GitHub repositories and GitHub's release CDN may serve manifest redirects. */
    fun allowsManifestRedirect(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        if (parsed.scheme != "https" || parsed.port != 443 || parsed.username.isNotEmpty() ||
            parsed.password.isNotEmpty() || parsed.fragment != null) return false
        return when (parsed.host) {
            "release-assets.githubusercontent.com" -> true // Signed, short-lived query parameters are expected here.
            "github.com" -> parsed.query == null && repositories.any { repository ->
                parsed.encodedPath == "/$repository/releases/latest/download/update.json" ||
                    parsed.encodedPath.matches(Regex("/${Regex.escape(repository)}/releases/download/v[0-9A-Za-z][0-9A-Za-z.+_-]{0,63}/update\\.json"))
            }
            else -> false
        }
    }

    /** Allow redirects to GitHub's asset CDN, the exact artifact URL, or the matching asset path on a bridged repo. */
    fun allowsApkRedirect(url: String, artifact: UpdateArtifact): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        if (parsed.scheme != "https" || parsed.port != 443 || parsed.username.isNotEmpty() ||
            parsed.password.isNotEmpty() || parsed.fragment != null) return false
        if (parsed.host == "release-assets.githubusercontent.com" || parsed.toString() == artifact.url) return true
        if (parsed.host != "github.com" || parsed.query != null) return false
        val expectedSuffix = artifact.url.substringAfter("/releases/download/", missingDelimiterValue = "")
        if (expectedSuffix.isEmpty()) return false
        return repositories.any { repo -> parsed.encodedPath == "/$repo/releases/download/$expectedSuffix" }
    }
}

internal data class UpdateResponse(val status: Int, val body: String)

internal class UpdateChecker(private val fetch: suspend () -> UpdateResponse = { UpdateTransport.fetch() }) {
    suspend fun check(installedCode: Int): UpdateResult = try {
        val response = fetch()
        when (response.status) {
            200 -> UpdatePolicy.select(response.body, installedCode)
            404 -> UpdateResult.NotPublished
            403, 429 -> UpdateResult.RateLimited
            else -> UpdateResult.ServiceError
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: java.io.IOException) {
        UpdateResult.NetworkError
    } catch (_: InvalidUpdateResponse) {
        UpdateResult.InvalidRelease
    }
}

internal class InvalidUpdateResponse : Exception()

/** Accept notes only from the same published version, never a moving latest-release response. */
internal fun releaseNotesFromTag(body: String, manifest: UpdateManifest): String {
    val value = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject }.getOrNull() ?: return ""
    fun text(key: String) = (value[key] as? kotlinx.serialization.json.JsonPrimitive)?.content
    return if (text("tag_name") == "v${manifest.versionName}" && text("html_url") == manifest.releaseUrl)
        text("body").orEmpty().trim().take(16_000) else ""
}

internal fun plainReleaseNotes(notes: String): String = notes.lineSequence().map { line ->
    line.trim().replace(Regex("^#{1,6}\\s+"), "").replace(Regex("^[-*+]\\s+"), "")
        .replace(Regex("\\[([^]]+)\\]\\([^)]+\\)"), "$1")
        .replace("**", "").replace("__", "").replace("`", "")
}.filter { it.isNotBlank() }.joinToString("\n").take(16_000)
