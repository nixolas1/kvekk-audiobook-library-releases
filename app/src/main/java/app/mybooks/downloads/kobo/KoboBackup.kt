package app.mybooks.downloads.kobo

import app.mybooks.downloads.HttpFileInput
import app.mybooks.sources.kobo.KoboAccount
import app.mybooks.sources.kobo.KoboBackupBook
import java.io.IOException
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONObject

/** Resolves authorized owned Kobo recordings into the ordinary download queue. */
object KoboBackup {
    enum class Stage { TOKEN, MANIFEST_HTTP, MANIFEST_PARSE }
    class Failure(val stage: Stage, val status: Int? = null) : IOException(
        "Kobo download failed at ${stage.name.lowercase().replace('_', ' ')}" +
            (status?.let { " (HTTP $it)." } ?: ".") + " Sync your library and try again."
    )
    private class HttpFailure(val status: Int) : IOException()

    private fun diagnostic(stage: Stage, event: String, status: Int? = null) {
        runCatching { android.util.Log.w("KoboBackup", "stage=${stage.name} event=$event" + (status?.let { " status=$it" } ?: "")) }
    }
    private suspend fun <T> at(stage: Stage, block: suspend () -> T): T = try {
        block()
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (failure: Failure) { throw failure }
    catch (failure: Exception) {
        val status = (failure as? HttpFailure)?.status
        val kind = when (failure) {
            is HttpFailure -> "http"
            is IllegalArgumentException -> "validation"
            is java.net.SocketTimeoutException -> "timeout"
            is IOException -> "io"
            else -> "other"
        }
        diagnostic(stage, "failed_$kind", status)
        throw Failure(stage, status)
    }

    internal data class Chapter(val id: Int, val url: String, val extension: String, val title: String? = null, val number: Int = id + 1) {
        val displayName: String get() = title ?: "Chapter $number"
        val fileName: String get() = "${app.mybooks.downloads.FileNames.sanitize(displayName)}.$extension"
    }

    fun urlProblem(value: String, allowAccountUrls: Boolean = false): String? {
        val url = value.toHttpUrlOrNull() ?: return "Enter a valid Kobo download URL."
        if (url.scheme != "https" || url.port != 443 || url.username.isNotEmpty() ||
            url.password.isNotEmpty() || url.fragment != null) return "Use an HTTPS download URL without account credentials."
        val host = url.host
        val kobo = host == "storedownloads.kobo.com"
        if (!kobo && !(allowAccountUrls && isSignedS3Redirect(url))) return "This download host is not supported for Kobo downloads."
        val names = url.queryParameterNames.map { it.lowercase(java.util.Locale.ROOT) }
        if (names.any { it in setOf("password", "access_token", "refresh_token", "authorization", "userkey") })
            return "Account credentials cannot be placed in a download URL."
        if (!allowAccountUrls && names.none { it in setOf("x-amz-signature", "signature", "sig", "token", "downloadtoken", "policy") })
            return "Use an authorized, signed Kobo download URL."
        return null
    }

    internal fun parseManifest(json: String, allowAccountUrls: Boolean = false): List<Chapter> {
        val root = JSONObject(json)
        require(!root.has("ContentKeys") && !root.has("Encryption") &&
            root.optString("DRMType", "None").equals("None", true) &&
            root.optString("DrmType", "None").equals("None", true)) { diagnostic(Stage.MANIFEST_PARSE, "protected_audio"); "This protected audio cannot use ordinary file downloads." }
        val spine = root.getJSONArray("Spine")
        require(spine.length() in 1..10000) { diagnostic(Stage.MANIFEST_PARSE, "chapter_count_invalid"); "The manifest has no supported chapters." }
        val navigationTitles = navigationTitles(root)
        val chapters = (0 until spine.length()).map { index ->
            val item = spine.getJSONObject(index)
            require(!item.has("Encryption") && !item.has("Key") &&
                item.optString("DRMType", "None").equals("None", true) &&
                item.optString("DrmType", "None").equals("None", true)) { diagnostic(Stage.MANIFEST_PARSE, "protected_audio"); "This protected audio cannot use ordinary file downloads." }
            val id = item.get("Id").toString().toIntOrNull()
                ?: run { diagnostic(Stage.MANIFEST_PARSE, "chapter_id_not_integer"); throw IllegalArgumentException("The manifest has an invalid chapter order.") }
            require(id in 0..99999) { diagnostic(Stage.MANIFEST_PARSE, "chapter_id_out_of_bounds"); "The manifest has an invalid chapter order." }
            val extension = item.getString("FileExtension").lowercase(java.util.Locale.ROOT)
            require(extension in setOf("mp3", "m4a", "m4b", "aac", "ogg", "flac", "wav")) {
                diagnostic(Stage.MANIFEST_PARSE, "unsupported_audio_format")
                "The manifest contains an unsupported audio format."
            }
            val url = item.getString("Url")
            require(urlProblem(url, allowAccountUrls) == null) { diagnostic(Stage.MANIFEST_PARSE, "unsupported_chapter_origin"); "The manifest contains an unsupported chapter URL." }
            val title = listOf("Title", "Name", "Label").firstNotNullOfOrNull { field ->
                (item.opt(field) as? String)?.replace(Regex("[\\p{Cntrl}]"), " ")?.trim()?.takeIf { it.isNotBlank() }?.take(500)
            }
            Chapter(id, url, extension, title ?: navigationTitles[id])
        }.sortedBy { it.id }.mapIndexed { index, chapter -> chapter.copy(number = index + 1) }
        require(chapters.map { it.id }.distinct().size == chapters.size) { diagnostic(Stage.MANIFEST_PARSE, "duplicate_chapter_id"); "The manifest repeats a chapter number." }
        return chapters
    }

    private fun navigationTitles(root: JSONObject): Map<Int, String> {
        val navigation = root.optJSONArray("Navigation") ?: return emptyMap()
        require(navigation.length() <= 20000) { "The chapter navigation is too large." }
        val entries = (0 until navigation.length()).mapNotNull { navigation.optJSONObject(it) }
            .mapNotNull { item ->
                val part = item.opt("PartId")?.toString()?.toIntOrNull() ?: return@mapNotNull null
                part to item
            }.groupBy({ it.first }, { it.second })
        return entries.mapNotNull { (part, items) ->
            // Multiple navigation entries in a part describe internal chapters. Do not replace them
            // with a partial first title or invent an equivalence with file boundaries.
            val item = items.singleOrNull() ?: return@mapNotNull null
            val offset = (item.opt("Offset") as? Number)?.toDouble() ?: return@mapNotNull null
            if (offset != 0.0) return@mapNotNull null
            val title = (item.opt("Title") as? String)?.replace(Regex("[\\p{Cntrl}]"), " ")?.trim()
                ?.takeIf { it.isNotBlank() }?.take(500) ?: return@mapNotNull null
            part to title
        }.toMap()
    }

    /** Resolves fresh owned-library delivery into the core queue without persisting bearer URLs. */
    internal suspend fun ownedChapters(book: KoboBackupBook, account: KoboAccount): List<Chapter> = withContext(Dispatchers.IO) {
        val token = at(Stage.TOKEN) { account.accessToken() }
        val manifestTransport = KoboTransferTransport(token, account::refreshAccessToken, media = false)
        val json = at(Stage.MANIFEST_HTTP) {
            manifestTransport.open(book.manifestUrl, emptyMap()).use { scoped ->
                val response = scoped.response
                if (response.code != 200) throw HttpFailure(response.code)
                val body = response.body ?: throw IOException("Kobo returned an empty manifest.")
                require(body.contentLength() <= MAX_MANIFEST_BYTES) { "The manifest is too large." }
                val output = ByteArrayOutputStream()
                body.byteStream().use { input ->
                    val buffer = ByteArray(8192)
                    while (output.size() <= MAX_MANIFEST_BYTES) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer, 0, minOf(buffer.size, MAX_MANIFEST_BYTES + 1 - output.size()))
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
                require(output.size() <= MAX_MANIFEST_BYTES) { "The manifest is too large." }
                output.toString("UTF-8")
            }
        }
        at(Stage.MANIFEST_PARSE) { parseManifest(json, true) }
    }

    suspend fun resolveOwnedFiles(book: KoboBackupBook, account: KoboAccount): List<HttpFileInput> = withContext(Dispatchers.IO) {
        val chapters = ownedChapters(book, account)
        val transport = KoboTransferTransport(account.accessToken(), account::refreshAccessToken)
        chapters.mapIndexed { index, chapter ->
            HttpFileInput(chapter.url, chapter.fileName, sequence = index, transport = transport,
                stableIdentity = "kobo:${book.id}:${chapter.id}")
        }
    }

    internal fun isAllowedDownloadHop(url: HttpUrl, fromKobo: Boolean, hop: Int): Boolean =
        if (url.host == "storedownloads.kobo.com") urlProblem(url.toString(), true) == null
        else isSignedS3Redirect(url) || fromKobo && hop > 0 && isSignedKoboRedirect(url)

    internal fun downloadRequest(url: HttpUrl, accessToken: String?): Request {
        require(urlProblem(url.toString(), accessToken != null) == null || isSignedS3Redirect(url) || isSignedKoboRedirect(url)) { "Unsupported Kobo download URL." }
        val request = Request.Builder().url(url).header("x-amz-request-payer", "requester")
        if (accessToken != null && url.host == "storedownloads.kobo.com") request.header("Authorization", "Bearer $accessToken")
        return request.build()
    }

    // Only the validated Kobo-origin redirect chain can introduce this origin.
    internal fun isSignedKoboRedirect(url: HttpUrl): Boolean {
        val kobo = url.host.endsWith(".kobo.com") || url.host.endsWith(".kobobooks.com")
        return kobo && url.scheme == "https" && url.port == 443 && url.username.isEmpty() &&
            url.password.isEmpty() && url.fragment == null &&
            url.queryParameterNames.any { it.equals("X-Amz-Signature", true) || it.equals("Signature", true) } &&
            url.queryParameterNames.none { it.lowercase(java.util.Locale.ROOT) in setOf("password", "access_token", "refresh_token", "authorization", "userkey") }
    }

    // S3 URLs require a Kobo redirect or an authenticated account library/manifest.
    // Initial direct S3 addresses must come from the authenticated Kobo library or manifest.
    internal fun isSignedS3Redirect(url: HttpUrl): Boolean {
        val host = url.host
        val s3 = Regex("(?:[a-z0-9.-]+\\.)?s3(?:[.-][a-z0-9-]+)?\\.amazonaws\\.com").matches(host)
        return s3 && url.scheme == "https" && url.port == 443 && url.username.isEmpty() &&
            url.password.isEmpty() && url.fragment == null &&
            url.queryParameterNames.any { it.equals("X-Amz-Signature", true) || it.equals("Signature", true) } &&
            url.queryParameterNames.none { it.lowercase(java.util.Locale.ROOT) in setOf("password", "access_token", "refresh_token", "authorization", "userkey") }
    }

    private const val MAX_MANIFEST_BYTES = 4 * 1024 * 1024
}
