package app.mybooks.sources.audible

import app.mybooks.sources.SourceException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONException
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Parses a `content/<asin>/licenserequest` reply and decrypts its voucher. Never logs or echoes secrets. */
internal object AudibleLicense {
    private val HEX32 = Regex("^[0-9a-fA-F]{32}$")
    private val IP_LITERAL = Regex("^[0-9.]+$")
    private const val MAX_URL = 4096

    fun parse(body: String, asin: String, deviceType: String, serial: String, customerId: String): AudibleDownload {
        val license = try { JSONObject(body).getJSONObject("content_license") }
        catch (e: JSONException) { throw SourceException.SourceChanged("licence reply malformed", e) }
        if (license.optString("status_code") != "Granted") {
            // A throttled request can fail ownership checks too. Never interpret it as lost ownership.
            // Do not expose the server's free-text message: it can contain account identifiers.
            val reasons = license.optJSONArray("license_denial_reasons")
            val throttled = (0 until (reasons?.length() ?: 0)).any { i ->
                reasons?.optJSONObject(i)?.optString("rejectionReason").equals("CustomerThrottled", ignoreCase = true)
            }
            throw AudibleDownloadException(
                if (throttled) AudibleDownloadException.Reason.THROTTLED
                else if ((reasons?.length() ?: 0) > 0) AudibleDownloadException.Reason.LICENSE_DENIED
                else AudibleDownloadException.Reason.NOT_OWNED,
            )
        }
        // The voucher is bound to the asin in the reply, which must be the one we asked for.
        if (license.optString("asin").let { it.isNotEmpty() && it != asin }) throw AudibleDownloadException(AudibleDownloadException.Reason.BAD_VOUCHER)
        val meta = license.optJSONObject("content_metadata")
        val rawUrl = meta?.optJSONObject("content_url")?.optString("offline_url").orEmpty()
        if (rawUrl.isEmpty()) throw AudibleDownloadException(AudibleDownloadException.Reason.NO_CONTENT_URL)
        val url = validateContentUrl(rawUrl) ?: throw AudibleDownloadException(AudibleDownloadException.Reason.BAD_URL)
        val voucher = license.optString("license_response")
        val (key, iv) = decryptVoucher(voucher, deviceType, serial, customerId, asin)
        val ref = meta?.optJSONObject("content_reference")
        val durationMs = listOf(meta?.optJSONObject("chapter_info"), ref)
            .firstNotNullOfOrNull { o -> o?.optLong("runtime_length_ms", 0L)?.takeIf { it > 0 } }
        return AudibleDownload(url, key, iv, "$asin.aaxc", durationMs)
    }

    /**
     * Structural check only: the URL came from the signed, HTTPS, no-redirect Audible API reply, so its host is
     * trusted as provider-returned, but it must still be plain HTTPS to a DNS name on the default port without
     * userinfo or fragment. Returns the normalised URL, or null.
     */
    fun validateContentUrl(raw: String): String? {
        if (raw.length > MAX_URL || raw.any { it.isISOControl() || it.isWhitespace() }) return null
        val u = raw.toHttpUrlOrNull() ?: return null
        val h = u.host
        if (u.scheme != "https" || u.port != 443 || u.encodedUsername.isNotEmpty() || u.encodedPassword.isNotEmpty() || u.fragment != null) return null
        if (!h.contains('.') || h.contains(':') || IP_LITERAL.matches(h) || h == "localhost" ||
            h.endsWith(".local") || h.endsWith(".localhost") || h.endsWith(".internal")
        ) return null
        return u.toString()
    }

    /** AES-128-CBC/NoPadding under SHA-256(deviceType+serial+customerId+asin); returns (keyHex, ivHex). */
    fun decryptVoucher(voucherB64: String, deviceType: String, serial: String, customerId: String, asin: String): Pair<String, String> {
        val bad = AudibleDownloadException(AudibleDownloadException.Reason.BAD_VOUCHER)
        val plain = try {
            val enc = Base64.getMimeDecoder().decode(voucherB64)
            if (enc.isEmpty() || enc.size % 16 != 0) throw bad
            val digest = MessageDigest.getInstance("SHA-256").digest((deviceType + serial + customerId + asin).toByteArray(Charsets.US_ASCII))
            val c = Cipher.getInstance("AES/CBC/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(digest.copyOfRange(0, 16), "AES"), IvParameterSpec(digest.copyOfRange(16, 32)))
            String(c.doFinal(enc), Charsets.ISO_8859_1).trimEnd('\u0000')
        } catch (e: AudibleDownloadException) { throw e } catch (_: Exception) { throw bad }
        val (key, iv) = try {
            JSONObject(plain).let { it.getString("key") to it.getString("iv") }
        } catch (_: JSONException) {
            // Some vouchers have trailing fields that break strict JSON; the reference falls back to this pattern.
            val m = Regex("^\\{\"key\":\"(.*?)\",\"iv\":\"(.*?)\",").find(plain) ?: throw bad
            m.groupValues[1] to m.groupValues[2]
        }
        if (!HEX32.matches(key) || !HEX32.matches(iv)) throw bad
        return key.lowercase() to iv.lowercase()
    }
}
