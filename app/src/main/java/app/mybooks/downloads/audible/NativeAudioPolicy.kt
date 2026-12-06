package app.mybooks.downloads.audible

import app.mybooks.downloads.UrlRules
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.UUID

/** Only this exception authorizes the existing AAC-LC acquisition fallback. */
internal class NativeAudioUnsupported : IOException("This native audio format is not available on this device.")

internal object NativeAudioPolicy {
    private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    fun jobId(value: String): String {
        require(uuid.matches(value)) { "Invalid offline package id" }
        return UUID.fromString(value).toString()
    }
    fun uri(id: String) = "audible-offline://${jobId(id)}"
    fun id(uri: String): String? = runCatching {
        val parsed = URI(uri)
        if (parsed.scheme != "audible-offline" || !parsed.rawPath.isNullOrEmpty() || parsed.rawQuery != null || parsed.rawFragment != null) null
        else parsed.rawAuthority?.takeIf(uuid::matches)?.let(::jobId)
    }.getOrNull()

    fun https(value: String): String {
        val url = UrlRules.httpsUrl(value) ?: throw NativeAudioUnsupported()
        if (url.port != 443 || url.fragment != null) throw NativeAudioUnsupported()
        return url.toString()
    }

    /** Opt-out affects new acquisitions, never the resumability of an existing native package. */
    fun shouldTryNative(enabled: Boolean, committed: Boolean, pending: Boolean) = enabled || committed || pending

    fun eligible(codec: String?, sampleRate: Int, allowAacLc: Boolean = false, allowXhe: Boolean = true): Boolean {
        val parts = codec?.split(',')?.map { it.trim() } ?: return false
        return (allowXhe && "mp4a.40.42" in parts) || (allowAacLc && "mp4a.40.2" in parts)
    }

    fun decodedAudioAllowed(audioObjectType: Int?, allowAacLc: Boolean = false, allowXhe: Boolean = true): Boolean =
        (allowXhe && audioObjectType == 42) || (allowAacLc && audioObjectType == 2)

    /** ISO MPEG-4 AudioSpecificConfig: escaped object types use 31 followed by six more bits. */
    fun audioObjectType(bytes: ByteArray): Int? {
        if (bytes.isEmpty()) return null
        val first = bytes[0].toInt() and 255
        val short = first ushr 3
        if (short != 31) return short.takeIf { it > 0 }
        if (bytes.size < 2) return null
        return 32 + (((first and 7) shl 3) or ((bytes[1].toInt() and 255) ushr 5))
    }

    /** The parser's default BaseURL is the MPD itself, which is not a downloadable audio file. */
    fun singleFileUrl(manifestUrl: String, candidate: String): String? = runCatching {
        https(candidate).takeIf { it != https(manifestUrl) }
    }.getOrNull()

    fun digest(value: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(value).joinToString("") { "%02x".format(it) }
}

/** Query/delete only the requested handle. Invalid/already-gone handles are idempotent; I/O failures are not. */
internal fun removeOfflineGrant(state: () -> Int, remove: () -> Unit) {
    val current = try { state() } catch (_: IllegalArgumentException) { return }
    if (current == 0) return // MediaDrm.OFFLINE_LICENSE_STATE_UNKNOWN (API 29).
    try { remove() } catch (_: IllegalArgumentException) { /* Already removed between query and removal. */ }
}
