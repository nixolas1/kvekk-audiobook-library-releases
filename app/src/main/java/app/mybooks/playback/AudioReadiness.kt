package app.mybooks.playback

import android.media.AudioTrack
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.session.SessionCommand
import java.util.concurrent.atomic.AtomicBoolean

internal fun audioMediaPositionMs(rendererPositionUs: Long, streamOffsetUs: Long): Long = (rendererPositionUs - streamOffsetUs) / 1000

/** A sample from the real sink, not ExoPlayer's pre-output standalone clock. */
internal data class AudioOutputSample(val epoch: Long, val baselineHead: Long, val head: Long,
    val baselinePositionMs: Long?, val positionMs: Long, val sampledAtMs: Long)

internal fun audioOutputAdvanced(sample: AudioOutputSample, anchorMs: Long, playerPositionMs: Long,
    nowMs: Long, speed: Float): Boolean {
    val frames = (sample.head - sample.baselineHead) and 0xffff_ffffL
    val tolerance = 150L + ((nowMs - sample.sampledAtMs).coerceIn(0, 250) * speed).toLong()
    return frames in 1..0x7fff_ffffL && sample.positionMs > maxOf(anchorMs, sample.baselinePositionMs ?: anchorMs) &&
        kotlin.math.abs(playerPositionMs - sample.positionMs) <= tolerance
}

internal fun audioOutputReady(sample: AudioOutputSample, minimumEpoch: Long, currentEpoch: Long, anchorMs: Long,
    playerPositionMs: Long, nowMs: Long, speed: Float): Boolean = sample.epoch == currentEpoch && sample.epoch >= minimumEpoch &&
    audioOutputAdvanced(sample, anchorMs, playerPositionMs, nowMs, speed)

internal object AudioReadinessCommands {
    const val NAME = "app.mybooks.audio_readiness"
    const val ARM = "arm"
    const val EPOCH = "epoch"
    const val REQUEST = "request"
    const val BOOK = "book"
    const val POSITION = "position"
    const val PENDING = "pending"
    const val ENABLED = "enabled"
    const val SAMPLED_AT = "sampled_at"
    val command by lazy { SessionCommand(NAME, Bundle.EMPTY) }
}

/**
 * Renderer offsets may arrive while the preceding file is still audible. Resolve them against
 * the sink's confirmed renderer position, never the renderer's read-ahead/current-file clock.
 */
internal class AudioMediaPositions {
    private val offsets = java.util.TreeSet<Long>()
    private var lastRegistered: Long? = null
    private var active: Long? = null

    fun streamOffset(value: Long) {
        // A backwards renderer timeline starts a fresh mapping after seek/replacement.
        if (lastRegistered?.let { value < it } == true) { offsets.clear(); active = null }
        offsets += value
        lastRegistered = value
    }

    fun positionMs(rendererPositionUs: Long): Long? {
        val offset = offsets.floor(rendererPositionUs) ?: return null
        active = offset
        // Earlier media epochs are no longer audible. Late samples must not revive them.
        offsets.headSet(offset, false).clear()
        return audioMediaPositionMs(rendererPositionUs, offset)
    }

    fun flushed() {
        // Keep the heard stream's mapping for same-file seeks; discard queued read-ahead offsets.
        val current = active ?: lastRegistered
        offsets.clear()
        current?.let(offsets::add)
        active = current
    }
}

/** Borrows the existing AudioTrack; Media3 retains ownership and all output configuration. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AudioReadinessMonitor(private val onSample: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val posted = AtomicBoolean(false)
    private val lock = Any()
    private var track: AudioTrack? = null
    private var epoch = 0L
    private val mediaPositions = AudioMediaPositions()
    private var baselineHead = 0L
    private var baselinePosition: Long? = null
    private var lastPosition: Long? = null
    private var latest: AudioOutputSample? = null
    @Volatile var watching = false

    fun trackCreated(value: AudioTrack) = synchronized(lock) {
        track = value; lastPosition = null; resetLocked(); signal(force = true)
    }
    fun arm(): Long = synchronized(lock) { resetLocked(); watching = true; epoch }
    fun streamOffset(value: Long) = synchronized(lock) {
        mediaPositions.streamOffset(value)
        // This describes queued media, not a new AudioTrack or a flush. The current output
        // remains confirmed until the service observes the actual media transition.
    }
    fun sinkPlay() = synchronized(lock) { resetLocked(); signal(force = true) }
    fun sinkFlush(reason: String = "flush") = synchronized(lock) {
        if (reason != "pause") mediaPositions.flushed()
        lastPosition = null; resetLocked(); signal(force = true)
    }
    fun cancel() { watching = false }
    fun snapshot(): AudioOutputSample? = synchronized(lock) { latest }
    fun currentEpoch(): Long = synchronized(lock) { epoch }
    fun position(positionUs: Long) = synchronized(lock) {
        if (positionUs == AudioSink.CURRENT_POSITION_NOT_SET) return@synchronized
        val current = track ?: return@synchronized
        val head = runCatching { current.playbackHeadPosition.toLong() and 0xffff_ffffL }.getOrNull() ?: return@synchronized
        val position = mediaPositions.positionMs(positionUs) ?: return@synchronized
        lastPosition = position
        latest = AudioOutputSample(epoch, baselineHead, head, baselinePosition, position, SystemClock.elapsedRealtime())
        if (watching) signal()
    }
    private fun resetLocked() {
        epoch++
        baselineHead = runCatching { track?.playbackHeadPosition?.toLong()?.and(0xffff_ffffL) ?: 0L }.getOrDefault(0L)
        baselinePosition = lastPosition
        latest = null
    }
    private fun signal(force: Boolean = false) {
        if ((watching || force) && posted.compareAndSet(false, true)) main.post { posted.set(false); onSample() }
    }
}
