package app.mybooks.playback

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaDrm
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.downloads.AudibleAudioConverter
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID

/** Original synthesized tones only; no accounts, network, AudioTrack or listener data. */
@RunWith(AndroidJUnit4::class)
class AudioFidelityFixtureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test fun remuxAndNeutralProcessorPreserveDecodedFixtureAudio() = runBlocking {
        assumeTrue(context.packageName == "app.mybooks.redesignqa")
        val directory = File(context.getExternalFilesDir(null), "fidelity-20261026").apply { mkdirs() }
        val report = JSONObject().put("scope", "MediaCodec decode and neutral SoundAudioProcessor; excludes AudioTrack/system resampling")
            .put("android_sdk", android.os.Build.VERSION.SDK_INT).put("capabilities", capabilities())
        val results = JSONArray(); report.put("fixtures", results)
        try {
            for (rate in listOf(22050, 44100)) {
                val source = File(directory, "source-$rate.m4a")
                instrumentation.context.assets.open("fidelity/aac-lc-$rate.m4a").use { input -> source.outputStream().use(input::copyTo) }
                val remuxed = File(directory, "remuxed-$rate.m4b")
                // Plain synthetic MP4: these inert zero parameters do not decrypt or access any account.
                AudibleAudioConverter().convert(source, remuxed, "00".repeat(16), "00".repeat(16))
                val before = encodedFacts(source); val after = encodedFacts(remuxed)
                assertEquals("AAC packet payload must survive remux", before.getString("payload_sha256"), after.getString("payload_sha256"))
                assertEquals("AAC decoder configuration must survive remux", before.getString("csd0_hex"), after.getString("csd0_hex"))
                val sourcePcm = decode(source); val remuxPcm = decode(remuxed)
                assertEquals(rate, sourcePcm.rate); assertEquals(2, sourcePcm.channels)
                assertEquals(rate, remuxPcm.rate); assertEquals(2, remuxPcm.channels)
                assertArrayEquals("Same AAC packets/configuration must decode identically", sourcePcm.bytes, remuxPcm.bytes)
                writeWav(File(directory, "mediacodec-$rate.wav"), sourcePcm)
                writeWav(File(directory, "remux-mediacodec-$rate.wav"), remuxPcm)
                val processor = SoundAudioProcessor()
                processor.setSettings(SoundSettings(enabled = false, gainsDb = listOf(0f, 8f, 0f, 0f, 0f)))
                val format = processor.configure(AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
                assertEquals(rate, format.sampleRate); assertEquals(2, format.channelCount)
                processor.flush()
                val input = ByteBuffer.allocateDirect(sourcePcm.bytes.size).order(ByteOrder.nativeOrder()).apply { put(sourcePcm.bytes); flip() }
                processor.queueInput(input)
                val output = processor.output.let { buffer -> ByteArray(buffer.remaining()).also(buffer::get) }
                assertArrayEquals("Disabled EQ with saved nonzero gains must retain every PCM sample", sourcePcm.bytes, output)
                writeWav(File(directory, "neutral-processor-$rate.wav"), sourcePcm.copy(bytes = output))
                processor.reset()
                results.put(JSONObject().put("source_rate_hz", rate).put("source", before).put("remux", after)
                    .put("decoder", sourcePcm.decoder).put("decoded_rate_hz", sourcePcm.rate).put("decoded_channels", sourcePcm.channels)
                    .put("decoded_pcm_bytes", sourcePcm.bytes.size).put("decoded_pcm_sha256", sha(sourcePcm.bytes))
                    .put("remux_pcm_bit_exact", true).put("neutral_processor_bit_exact", true))
            }
            report.put("complete", true)
        } finally {
            File(directory, "report.json").writeText(report.toString(2))
        }
        Unit
    }

    private fun capabilities(): JSONObject {
        val widevine = UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed")
        val supported = MediaDrm.isCryptoSchemeSupported(widevine)
        val report = JSONObject().put("widevine_scheme_supported", supported)
        if (supported) runCatching { MediaDrm(widevine).use { it.getPropertyString("securityLevel") } }
            .getOrNull()?.let { report.put("widevine_security_level", it) }
        val decoders = JSONArray(); val heEncoders = JSONArray()
        MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.forEach { codec ->
            val type = codec.supportedTypes.firstOrNull { it.equals("audio/mp4a-latm", true) } ?: return@forEach
            val profiles = runCatching { codec.getCapabilitiesForType(type).profileLevels.map { it.profile } }.getOrDefault(emptyList())
            if (!codec.isEncoder && MediaCodecInfo.CodecProfileLevel.AACObjectXHE in profiles) decoders.put(codec.name)
            if (codec.isEncoder && MediaCodecInfo.CodecProfileLevel.AACObjectHE in profiles) heEncoders.put(codec.name)
        }
        return report.put("xhe_aac_decoder_names", decoders).put("he_aac_encoder_names", heEncoders)
    }

    private fun encodedFacts(file: File): JSONObject {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            val format = extractor.getTrackFormat(track); extractor.selectTrack(track)
            val csd = format.getByteBuffer("csd-0")?.duplicate()?.let { ByteArray(it.remaining()).also(it::get) } ?: byteArrayOf()
            val digest = MessageDigest.getInstance("SHA-256"); val buffer = ByteBuffer.allocate(1024 * 1024); var packets = 0
            while (true) {
                buffer.clear(); val count = extractor.readSampleData(buffer, 0)
                if (count < 0) break
                val bytes = ByteArray(count); buffer.position(0); buffer.get(bytes); digest.update(bytes); packets++
                extractor.advance()
            }
            return JSONObject().put("container_rate_hz", format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                .put("channels", format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)).put("mime", format.getString(MediaFormat.KEY_MIME))
                .put("csd0_hex", hex(csd)).put("payload_sha256", hex(digest.digest())).put("packets", packets)
        } finally { extractor.release() }
    }

    private data class Pcm(val rate: Int, val channels: Int, val bytes: ByteArray, val decoder: String)
    private fun decode(file: File): Pcm {
        val extractor = MediaExtractor(); var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            val inputFormat = extractor.getTrackFormat(track); extractor.selectTrack(track)
            val decoder = MediaCodec.createDecoderByType(inputFormat.getString(MediaFormat.KEY_MIME)!!); codec = decoder
            decoder.configure(inputFormat, null, null, 0); decoder.start()
            var inputEnded = false; var outputEnded = false
            var rate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE); var channels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val bytes = ByteArrayOutputStream(); val info = MediaCodec.BufferInfo(); val deadline = SystemClock.elapsedRealtime() + 15_000
            while (!outputEnded && SystemClock.elapsedRealtime() < deadline) {
                if (!inputEnded) {
                    val index = decoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = decoder.getInputBuffer(index)!!; buffer.clear()
                        val count = extractor.readSampleData(buffer, 0)
                        if (count < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputEnded = true
                        } else { decoder.queueInputBuffer(index, 0, count, extractor.sampleTime.coerceAtLeast(0), 0); extractor.advance() }
                    }
                }
                val index = decoder.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val output = decoder.outputFormat; rate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (output.containsKey(MediaFormat.KEY_PCM_ENCODING)) assertEquals(C.ENCODING_PCM_16BIT, output.getInteger(MediaFormat.KEY_PCM_ENCODING))
                } else if (index >= 0) {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val buffer = decoder.getOutputBuffer(index)!!.duplicate().apply { position(info.offset); limit(info.offset + info.size) }
                        val chunk = ByteArray(buffer.remaining()); buffer.get(chunk); bytes.write(chunk)
                    }
                    outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    decoder.releaseOutputBuffer(index, false)
                }
            }
            assertTrue("Decoder must reach EOS", outputEnded); assertTrue(bytes.size() > 0)
            return Pcm(rate, channels, bytes.toByteArray(), decoder.name)
        } finally { codec?.runCatching { stop(); release() }; extractor.release() }
    }

    private fun writeWav(file: File, pcm: Pcm) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(pcm.bytes.size + 36).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(pcm.channels.toShort()).putInt(pcm.rate).putInt(pcm.rate * pcm.channels * 2)
            .putShort((pcm.channels * 2).toShort()).putShort(16).put("data".toByteArray()).putInt(pcm.bytes.size).array()
        file.outputStream().use { it.write(header); it.write(pcm.bytes) }
    }
    private fun sha(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
}
