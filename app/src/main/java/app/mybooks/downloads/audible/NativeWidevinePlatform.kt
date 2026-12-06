package app.mybooks.downloads.audible

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaCrypto
import android.media.MediaDrm
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.NotProvisionedException
import android.os.Build
import android.os.SystemClock
import androidx.media3.common.C
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException

/** Platform CDM only: offline key-set identifiers are opaque handles, never extracted content keys. */
class NativeWidevinePlatform(
    private val requestLicense: suspend (ByteArray) -> ByteArray,
    private val provision: suspend (String, ByteArray) -> ByteArray = { url, data -> NativeAudioHttp().provision(url, data) },
) {
    data class DecodedAudio(val sampleRate: Int, val channels: Int, val durationMs: Long?, val audioObjectType: Int? = null)

    suspend fun acquire(initData: ByteArray, mimeType: String, onAcquired: (ByteArray) -> Unit = {}): ByteArray =
        withTimeout(90_000) { withSession { drm, session ->
            val request = drm.getKeyRequest(session, initData, mimeType, MediaDrm.KEY_TYPE_OFFLINE, null)
            val response = withTimeout(45_000) { requestLicense(request.data) }
            currentCoroutineContext().ensureActive()
            val keys = drm.provideKeyResponse(session, response)?.takeIf { it.isNotEmpty() } ?: throw NativeAudioUnsupported()
            var journaled = false
            try {
                // A durable pending journal is written before cancellation can drop the returning handle.
                withContext(NonCancellable) { onAcquired(keys); journaled = true }
                currentCoroutineContext().ensureActive()
                keys
            } catch (error: Throwable) {
                if (!journaled) runCatching { if (Build.VERSION.SDK_INT >= 29) drm.removeOfflineLicense(keys) }
                throw error
            }
        } }

    suspend fun renew(keySetId: ByteArray, onAcquired: (ByteArray) -> Unit = {}): ByteArray =
        withTimeout(90_000) { withSession { drm, session ->
            drm.restoreKeys(session, keySetId)
            val request = drm.getKeyRequest(session, null, "audio/mp4", MediaDrm.KEY_TYPE_OFFLINE, null)
            val response = withTimeout(45_000) { requestLicense(request.data) }
            currentCoroutineContext().ensureActive()
            val updated = drm.provideKeyResponse(session, response)?.takeIf { it.isNotEmpty() } ?: throw NativeAudioUnsupported()
            try { withContext(NonCancellable) { onAcquired(updated) } }
            catch (error: Throwable) {
                // A renewed grant may keep the original handle. Never delete that still-recoverable license.
                if (!updated.contentEquals(keySetId)) runCatching { if (Build.VERSION.SDK_INT >= 29) drm.removeOfflineLicense(updated) }
                throw error
            }
            updated
        } }

    suspend fun durations(keySetId: ByteArray): Pair<Long?, Long?> = withSession { drm, session ->
        drm.restoreKeys(session, keySetId)
        val status = drm.queryKeyStatus(session)
        status["LicenseDurationRemaining"]?.toLongOrNull() to status["PlaybackDurationRemaining"]?.toLongOrNull()
    }

    suspend fun remove(keySetId: ByteArray) = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 29) throw NativeAudioUnsupported()
        val drm = MediaDrm(C.WIDEVINE_UUID)
        try {
            removeOfflineGrant({ drm.getOfflineLicenseState(keySetId) }, { drm.removeOfflineLicense(keySetId) })
        } finally { drm.release() }
    }

    /** Verifies actual secure decoding without AudioTrack, audio focus, audible output or plaintext files. */
    suspend fun probe(file: File, keySetId: ByteArray, minSampleRate: Int = 32_000): DecodedAudio = withTimeout(20_000) {
        withSession { drm, session ->
            drm.restoreKeys(session, keySetId)
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            var crypto: MediaCrypto? = null
            try {
                extractor.setDataSource(file.absolutePath)
                val audio = (0 until extractor.trackCount).filter {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                }
                if (audio.size != 1) throw NativeAudioUnsupported()
                val format = extractor.getTrackFormat(audio.single())
                val mime = format.getString(MediaFormat.KEY_MIME) ?: throw NativeAudioUnsupported()
                extractor.selectTrack(audio.single())
                crypto = MediaCrypto(C.WIDEVINE_UUID, session)
                if (crypto.requiresSecureDecoderComponent(mime)) format.setFeatureEnabled(MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback, true)
                val decoder = MediaCodecList(MediaCodecList.ALL_CODECS).findDecoderForFormat(format) ?: throw NativeAudioUnsupported()
                codec = MediaCodec.createByCodecName(decoder)
                codec.configure(format, null, crypto, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                val cryptoInfo = MediaCodec.CryptoInfo()
                val deadline = SystemClock.elapsedRealtime() + 15_000
                var encryptedAt: Long? = null
                var sentEnd = false
                var count = 0
                while (SystemClock.elapsedRealtime() < deadline) {
                    currentCoroutineContext().ensureActive()
                    if (!sentEnd) {
                        val input = codec.dequeueInputBuffer(10_000)
                        if (input >= 0) {
                            val buffer = codec.getInputBuffer(input) ?: throw IOException("Native decoder has no input buffer")
                            buffer.clear()
                            val size = extractor.readSampleData(buffer, 0)
                            if (size < 0 || ++count > 512) {
                                codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                sentEnd = true
                            } else {
                                val time = extractor.sampleTime
                                if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) {
                                    if (!extractor.getSampleCryptoInfo(cryptoInfo)) throw IOException("Native audio has no encryption information")
                                    codec.queueSecureInputBuffer(input, 0, cryptoInfo, time, 0)
                                    if (encryptedAt == null) encryptedAt = time
                                } else codec.queueInputBuffer(input, 0, size, time, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val output = codec.dequeueOutputBuffer(info, 10_000)
                    if (output >= 0) {
                        try {
                            if (info.size > 0 && encryptedAt?.let { info.presentationTimeUs >= it } == true) {
                                val decoded = codec.outputFormat
                                val sampleRate = decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                val channels = decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                if (sampleRate < minSampleRate || channels !in 1..2) throw NativeAudioUnsupported()
                                val asc = format.getByteBuffer("csd-0")?.duplicate()?.let { config ->
                                    ByteArray(config.remaining()).also { config.get(it) }
                                }
                                return@withSession DecodedAudio(sampleRate, channels,
                                    if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000 else null,
                                    asc?.let(NativeAudioPolicy::audioObjectType))
                            }
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                        } finally { codec.releaseOutputBuffer(output, false) }
                    }
                }
                throw IOException("Native audio did not produce verified decoded output")
            } finally {
                codec?.let { runCatching { it.stop() }; it.release() }
                crypto?.release()
                extractor.release()
            }
        }
    }

    private suspend fun <T> withSession(block: suspend (MediaDrm, ByteArray) -> T): T = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 29 || !MediaDrm.isCryptoSchemeSupported(C.WIDEVINE_UUID)) throw NativeAudioUnsupported()
        val drm = MediaDrm(C.WIDEVINE_UUID)
        var session: ByteArray? = null
        try {
            session = try { drm.openSession() } catch (_: NotProvisionedException) {
                val request = drm.provisionRequest
                val response = withTimeout(45_000) { provision(request.defaultUrl, request.data) }
                currentCoroutineContext().ensureActive()
                drm.provideProvisionResponse(response)
                drm.openSession()
            }
            block(drm, session)
        } finally { session?.let { runCatching { drm.closeSession(it) } }; drm.release() }
    }

    companion object {
        fun supported(): Boolean = Build.VERSION.SDK_INT >= 29 && runCatching {
            MediaDrm.isCryptoSchemeSupported(C.WIDEVINE_UUID)
        }.getOrDefault(false)

        fun supportsXheDecoder(): Boolean = supported() && runCatching {
            MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.any { codec -> !codec.isEncoder && codec.supportedTypes.any { type ->
                type.equals("audio/mp4a-latm", true) && codec.getCapabilitiesForType(type).profileLevels.any { it.profile == 42 }
            } }
        }.getOrDefault(false)
    }
}
