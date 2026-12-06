package app.mybooks.downloads.audible

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.dash.manifest.Representation
import java.io.ByteArrayInputStream

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object SingleFileDash {
    data class Selection(val url: String, val format: Format, val initData: ByteArray, val identity: String) {
        override fun toString() = "NativeAudioSelection(redacted)"
    }
    fun parse(url: String, bytes: ByteArray, allowAacLc: Boolean = false, allowXhe: Boolean = true): Selection {
        if (bytes.size > 2 * 1024 * 1024) throw NativeAudioUnsupported()
        val text = bytes.toString(Charsets.UTF_8)
        if (text.contains("<!DOCTYPE", true) || text.contains("<!ENTITY", true)) throw NativeAudioUnsupported()
        val manifest = try { DashManifestParser().parse(Uri.parse(NativeAudioPolicy.https(url)), ByteArrayInputStream(bytes)) }
        catch (_: java.io.IOException) { throw NativeAudioUnsupported() }
        if (manifest.dynamic || manifest.periodCount != 1 || manifest.getPeriod(0).startMs != 0L) throw NativeAudioUnsupported()
        val audio = manifest.getPeriod(0).adaptationSets.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (audio.size != 1) throw NativeAudioUnsupported()
        val candidates = audio.single().representations.filterIsInstance<Representation.SingleSegmentRepresentation>()
            .filter { NativeAudioPolicy.eligible(it.format.codecs, it.format.sampleRate, allowAacLc = allowAacLc, allowXhe = allowXhe) }
            .sortedWith(compareByDescending<Representation.SingleSegmentRepresentation> { it.format.codecs?.contains("mp4a.40.42") == true }
                .thenByDescending { it.format.bitrate }
                .thenByDescending { it.format.sampleRate })
        for (representation in candidates) {
            val format = representation.format
            if (format.channelCount > 2 || format.sampleMimeType != "audio/mp4a-latm") continue
            val drm = format.drmInitData ?: continue
            if (drm.schemeType != null && drm.schemeType !in listOf("cenc", "cbcs")) continue
            val schemes = (0 until drm.schemeDataCount).map { drm[it] }.filter { it.uuid == C.WIDEVINE_UUID && it.hasData() }
            if (schemes.size != 1) continue
            val base = representation.baseUrls.firstOrNull()?.url ?: continue
            val safe = NativeAudioPolicy.singleFileUrl(url, base) ?: continue
            // A separate initialization file or segmented URL would not make a complete offline MP4.
            val initialization = representation.initializationUri?.resolveUriString(base)
            val index = representation.indexUri?.resolveUriString(base)
            if ((initialization != null && runCatching { NativeAudioPolicy.https(initialization) }.getOrNull() != safe) ||
                (index != null && runCatching { NativeAudioPolicy.https(index) }.getOrNull() != safe)) continue
            val initData = schemes.single().data ?: continue
            val identity = NativeAudioPolicy.digest(listOf(format.id.orEmpty(), format.codecs.orEmpty(), format.sampleRate,
                format.channelCount, format.bitrate, java.net.URI(safe).host, java.net.URI(safe).rawPath, NativeAudioPolicy.digest(initData)).joinToString("|").toByteArray())
            return Selection(safe, format, initData, identity)
        }
        throw NativeAudioUnsupported()
    }
}
