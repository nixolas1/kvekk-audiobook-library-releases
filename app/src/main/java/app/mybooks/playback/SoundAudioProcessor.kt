package app.mybooks.playback

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink

/**
 * Media3 stage running [SoundDsp] on 16-bit PCM. Other encodings (and unsupported channel counts)
 * pass through untouched. Mono becomes stereo so balance works. Placed before the sink's
 * speed/pitch stage, so EQ is applied to the unshifted signal.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SoundAudioProcessor : BaseAudioProcessor() {
    @Volatile private var settings = SoundSettings()
    @Volatile private var dsp: SoundDsp? = null

    @Synchronized
    fun setSettings(value: SoundSettings) {
        settings = value
        dsp?.setSettings(value)
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount < 1) return AudioFormat.NOT_SET
        val channels = if (inputAudioFormat.channelCount == 1) 2 else inputAudioFormat.channelCount
        return AudioFormat(inputAudioFormat.sampleRate, channels, C.ENCODING_PCM_16BIT)
    }

    @Synchronized
    override fun onFlush() {
        // Seek, format change or reconfigure: forget filter memory.
        dsp = if (inputAudioFormat == AudioFormat.NOT_SET) null
        else SoundDsp(inputAudioFormat.sampleRate, inputAudioFormat.channelCount, settings)
    }

    override fun onReset() { dsp = null }

    override fun queueInput(inputBuffer: java.nio.ByteBuffer) {
        val kernel = dsp ?: return
        val frames = inputBuffer.remaining() / inputAudioFormat.bytesPerFrame
        if (frames == 0) { inputBuffer.position(inputBuffer.limit()); return }
        val out = replaceOutputBuffer(frames * outputAudioFormat.bytesPerFrame)
        kernel.process(inputBuffer, out)
        out.flip()
    }
}

/**
 * Renderers using a PCM-only sink (no float output, no offload) so [processor] always sees 16-bit audio.
 *
 * Speed and pitch are applied by the platform AudioTrack, not Media3's Sonic processor. With Sonic,
 * every PlaybackParameters change mid-playback drains the whole processor pipeline to end of stream
 * and then flushes it. In Media3 1.8.0 (unchanged in 1.11.1) that drain can livelock when pitch != 1:
 * AudioProcessingPipeline re-queues end of stream on Sonic on every pass, and Sonic's resampler keeps
 * emitting one more frame, so the drain never ends. The ExoPlayer playback thread (nice -16) then
 * spins at 100% CPU forever, even while paused. The phone lags and audio stops while the session
 * still reports PLAYING. Dragging the pitch slider triggered it within seconds. A JVM repro showed it
 * at 22.05/44.1/48 kHz (e.g. -2 semitones at 44.1 kHz) but never with pitch == 1, which is why speed
 * changes alone were safe. AudioTrack playback params take effect with no drain or flush, so that
 * path never runs. Do not switch this back to false without re-testing rapid pitch changes on real
 * speech.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class SoundRenderersFactory(context: Context, private val processor: SoundAudioProcessor,
    private val monitor: AudioOutputMonitor? = null, private val readiness: AudioReadinessMonitor? = null) : DefaultRenderersFactory(context) {
    public override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
        DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(false)
            .setEnableAudioTrackPlaybackParams(true)
            .setAudioProcessors(arrayOf(processor))
            .setAudioOffloadSupportProvider { _, _ -> AudioOffloadSupport.DEFAULT_UNSUPPORTED }
            .apply {
                if (monitor != null || readiness != null) setAudioTrackProvider { config, attributes, sessionId, trackContext ->
                    DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config, attributes, sessionId, trackContext)
                        .also { track -> monitor?.trackCreated(track); readiness?.trackCreated(track) }
                }
            }
            .build()
            .let { sink -> object : ForwardingAudioSink(sink) {
                override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) { readiness?.streamOffset(outputStreamOffsetUs); super.setOutputStreamOffsetUs(outputStreamOffsetUs) }
                override fun play() { readiness?.sinkPlay(); super.play() }
                override fun pause() { super.pause(); readiness?.sinkFlush("pause") }
                override fun flush() { super.flush(); readiness?.sinkFlush() }
                override fun reset() { super.reset(); readiness?.sinkFlush("reset") }
                override fun getCurrentPositionUs(sourceEnded: Boolean): Long = super.getCurrentPositionUs(sourceEnded).also { readiness?.position(it) }
                // Compressed passthrough would skip EQ even when offload is disabled.
                override fun getFormatSupport(format: Format): Int =
                    if (format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format)
                    else AudioSink.SINK_FORMAT_UNSUPPORTED
                override fun supportsFormat(format: Format) = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED
            } }
}
