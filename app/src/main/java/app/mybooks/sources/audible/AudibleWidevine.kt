package app.mybooks.sources.audible

import app.mybooks.sources.SourceException
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Base64

/** Transient offer only. Signed provider addresses must remain outside portable library/backup data. */
data class AudibleWidevineDownload(
    val asin: String,
    val manifestUrl: String,
    val representationIdentity: String,
    val accountScope: String,
    val codec: String,
    val durationMs: Long?,
    val chapters: List<AudibleWidevineChapter> = emptyList(),
) {
    override fun toString() = "AudibleWidevineDownload(asin=$asin, codec=$codec, ***)"
}

data class AudibleWidevineChapter(val title: String, val startMs: Long, val endMs: Long)

/** Audible's Widevine API transports native CDM messages, never raw content keys. */
internal object AudibleWidevine {
    const val MAX_OFFER_BODY = 2L * 1024 * 1024
    const val MAX_LICENSE_BODY = 4L * 1024 * 1024
    const val MAX_CHALLENGE_BYTES = 1024 * 1024
    private const val MAX_LICENSE_BYTES = 2 * 1024 * 1024
    private const val MAX_DURATION_MS = 366L * 24 * 60 * 60 * 1000
    private const val MAX_CHAPTERS = 4096
    private val CODECS = setOf("mp4a.40.42", "mp4a.40.2")

    fun accountScope(credentials: AudibleCredentials): String? {
        if (credentials.deviceType != AudibleProtocol.ANDROID_DEVICE_TYPE ||
            credentials.deviceSerial.isNullOrBlank() || credentials.customerId.isNullOrBlank()) return null
        // Bearer and ADP tokens can rotate; bind the stored device/account registration, not its tokens.
        return digest("audible-widevine-account-v1", credentials.marketId, credentials.deviceType.orEmpty(),
            credentials.deviceSerial.orEmpty(), credentials.customerId.orEmpty())
    }

    fun requestBody() = JSONObject()
        .put("supported_media_features", JSONObject()
            .put("drm_types", JSONArray(listOf("Widevine", "Mpeg")))
            .put("codecs", JSONArray(listOf("mp4a.40.42", "mp4a.40.2")))
            .put("chapter_titles_type", "Tree").put("previews", false).put("catalog_samples", false))
        .put("quality", "High").put("consumption_type", "Download").put("tenant_id", "Audible")
        .put("spatial", false).put("response_groups", "last_position_heard,pdf_url,content_reference,chapter_info")
        .toString()

    fun parseOffer(body: String, asin: String, scope: String): AudibleWidevineDownload? {
        val license = json(body).optJSONObject("content_license") ?: malformed()
        when (license.optString("status_code")) {
            "Granted" -> Unit
            "Denied" -> {
                val reasons = license.optJSONArray("license_denial_reasons")
                val throttled = (0 until (reasons?.length() ?: 0)).any {
                    reasons?.optJSONObject(it)?.optString("rejectionReason").equals("CustomerThrottled", true)
                }
                throw AudibleDownloadException(if (throttled) AudibleDownloadException.Reason.THROTTLED
                    else AudibleDownloadException.Reason.LICENSE_DENIED)
            }
            else -> malformed()
        }
        if (license.optString("asin") != asin) malformed()
        val drm = license.optString("drm_type")
        if (drm.isBlank()) malformed()
        // Mpeg/Adrm are explicit provider fallbacks. They are handled by the existing acquisition path.
        if (drm in setOf("Mpeg", "Adrm")) return null
        if (drm != "Widevine") malformed()
        val metadata = license.optJSONObject("content_metadata") ?: malformed()
        val reference = metadata.optJSONObject("content_reference") ?: malformed()
        val codec = reference.optString("codec")
        if (codec.isBlank()) malformed()
        if (codec !in CODECS) return null
        // For Widevine this field is a signed MPD URL, not an AES voucher or CDM license response.
        val manifestUrl = AudibleLicense.validateContentUrl(license.optString("license_response")) ?: malformed()
        val acr = reference.optString("acr").takeIf { it.isNotBlank() } ?: license.optString("acr")
        if (reference.optString("asin").let { it.isNotBlank() && it != asin }) malformed()
        // AudibleApi's ContentReference has ACR, numeric-or-string file_version and a version string.
        val fileVersion = reference.opt("file_version")?.takeUnless { it === JSONObject.NULL }?.let {
            when (it) {
                is Number -> it.toLong().takeIf { value -> value >= 0 }?.toString()
                is String -> it.toLongOrNull()?.takeIf { value -> value >= 0 }?.toString()
                else -> malformed()
            }
        }.orEmpty()
        val version = reference.optString("version")
        if (acr.length > 1024 || version.length > 256) malformed()
        // A missing provider identity is an unsupported offer, not an invitation to key caches by signed URL.
        if (acr.isBlank() || fileVersion.isBlank() && version.isBlank()) return null
        val chapterInfo = metadata.optJSONObject("chapter_info")
        val duration = (chapterInfo?.optLong("runtime_length_ms", 0L)?.takeIf { it > 0 }
            ?: reference.optLong("runtime_length_ms", 0L)).takeIf { it in 1..MAX_DURATION_MS }
        return AudibleWidevineDownload(asin, manifestUrl,
            digest("audible-widevine-recording-v1", asin, acr, fileVersion, version, codec), scope, codec, duration,
            parseChapters(chapterInfo?.optJSONArray("chapters"), duration))
    }

    fun licenseBody(challenge: ByteArray): String {
        if (challenge.isEmpty() || challenge.size > MAX_CHALLENGE_BYTES) malformed()
        return JSONObject().put("consumption_type", "Download").put("drm_type", "Widevine")
            .put("tenant_id", "Audible").put("licenseChallenge", Base64.getEncoder().encodeToString(challenge)).toString()
    }

    fun parseLicense(body: String): ByteArray {
        val response = json(body)
        // Never echo the provider's free-text rejection reason: it may contain account data.
        if (!response.isNull("message") || !response.isNull("reason")) malformed()
        val encoded = response.optString("license").trim()
        if (encoded.isEmpty() || encoded.length > ((MAX_LICENSE_BYTES + 2) / 3) * 4) malformed()
        val bytes = try { Base64.getDecoder().decode(encoded) } catch (_: IllegalArgumentException) { malformed() }
        if (bytes.isEmpty() || bytes.size > MAX_LICENSE_BYTES) malformed()
        return bytes
    }

    private fun parseChapters(array: JSONArray?, duration: Long?): List<AudibleWidevineChapter> {
        if (array == null) return emptyList()
        val output = mutableListOf<AudibleWidevineChapter>()
        var visited = 0
        fun visit(chapters: JSONArray, depth: Int) {
            if (depth > 12) malformed()
            for (index in 0 until chapters.length()) {
                if (++visited > MAX_CHAPTERS) malformed()
                val chapter = chapters.optJSONObject(index) ?: malformed()
                val children = chapter.optJSONArray("chapters")
                if (children != null && children.length() > 0) { visit(children, depth + 1); continue }
                val title = chapter.optString("title").take(512).trim()
                val start = chapter.optLong("start_offset_ms", -1)
                val length = chapter.optLong("length_ms", -1)
                if (title.isEmpty() || start < 0 || length <= 0 || start > MAX_DURATION_MS - length) continue
                val end = start + length
                if (end > MAX_DURATION_MS || duration != null && end > duration) continue
                output += AudibleWidevineChapter(title, start, end)
            }
        }
        visit(array, 0)
        return output.distinctBy { it.startMs }.sortedBy { it.startMs }
    }

    private fun json(body: String): JSONObject = try { JSONObject(body) } catch (_: Exception) { malformed() }
    private fun digest(vararg fields: String): String = MessageDigest.getInstance("SHA-256")
        .digest(fields.joinToString("\u0000").toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    private fun malformed(): Nothing = throw SourceException.SourceChanged("Audible protected-audio reply is invalid")
}
