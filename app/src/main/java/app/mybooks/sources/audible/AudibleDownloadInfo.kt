package app.mybooks.sources.audible

import org.json.JSONObject

/** Bytes reported by Audible for this recording and requested format family. */
data class AudibleDownloadInfo(val estimatedBytes: Long?, val codec: String?) {
    companion object {
        internal fun parse(body: String, asin: String, enhanced: Boolean, allowAacLc: Boolean = false): AudibleDownloadInfo {
            val reference = JSONObject(body).optJSONObject("content_metadata")?.optJSONObject("content_reference")
                ?: return AudibleDownloadInfo(null, null)
            val codec = reference.optString("codec")
            val supported = if (enhanced) codec == "mp4a.40.42" || (allowAacLc && codec == "mp4a.40.2")
                else codec.lowercase() in setOf("aax", "aaxc", "mp4a.40.2", "aax_44_128", "aax_44_64", "aax_22_64", "aax_22_32", "lc_128_44100_stereo", "lc_64_44100_stereo", "lc_64_22050_stereo", "lc_32_22050_stereo")
            if (reference.optString("asin") != asin || !supported) return AudibleDownloadInfo(null, null)
            return AudibleDownloadInfo(reference.optLong("content_size_in_bytes", 0).takeIf { it > 0 }, codec)
        }
    }
}
