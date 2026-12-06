package app.mybooks.playback

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Biquad coefficients (normalised, a0 = 1) for one band. */
internal class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
    val isIdentity get() = b0 == 1.0 && b1 == 0.0 && b2 == 0.0 && a1 == 0.0 && a2 == 0.0

    /** Magnitude of the frequency response at [hz] for [sampleRate]. */
    fun magnitude(hz: Double, sampleRate: Int): Double {
        val w = 2 * PI * hz / sampleRate
        val c1 = cos(w); val s1 = sin(w); val c2 = cos(2 * w); val s2 = sin(2 * w)
        val nr = b0 + b1 * c1 + b2 * c2; val ni = -(b1 * s1 + b2 * s2)
        val dr = 1 + a1 * c1 + a2 * c2; val di = -(a1 * s1 + a2 * s2)
        return sqrt((nr * nr + ni * ni) / (dr * dr + di * di))
    }

    companion object {
        val IDENTITY = Biquad(1.0, 0.0, 0.0, 0.0, 0.0)
        private const val PEAK_Q = 1.0

        /** RBJ cookbook filter for [band] at [gainDb]; exact identity at ~0 dB. Centre clamped below Nyquist. */
        fun design(band: SoundBands.Band, gainDb: Float, sampleRate: Int): Biquad {
            if (abs(gainDb) < 1e-3f) return IDENTITY
            val f = min(band.frequencyHz.toDouble(), sampleRate * 0.45)
            val w0 = 2 * PI * f / sampleRate
            val cw = cos(w0); val sw = sin(w0)
            val a = 10.0.pow(gainDb / 40.0)
            val b0: Double; val b1: Double; val b2: Double; val a0: Double; val a1: Double; val a2: Double
            when (band.kind) {
                SoundBands.Kind.PEAK -> {
                    val alpha = sw / (2 * PEAK_Q)
                    b0 = 1 + alpha * a; b1 = -2 * cw; b2 = 1 - alpha * a
                    a0 = 1 + alpha / a; a1 = -2 * cw; a2 = 1 - alpha / a
                }
                SoundBands.Kind.LOW_SHELF -> {
                    val t = 2 * sqrt(a) * (sw / 2 * sqrt(2.0))
                    b0 = a * ((a + 1) - (a - 1) * cw + t); b1 = 2 * a * ((a - 1) - (a + 1) * cw); b2 = a * ((a + 1) - (a - 1) * cw - t)
                    a0 = (a + 1) + (a - 1) * cw + t; a1 = -2 * ((a - 1) + (a + 1) * cw); a2 = (a + 1) + (a - 1) * cw - t
                }
                SoundBands.Kind.HIGH_SHELF -> {
                    val t = 2 * sqrt(a) * (sw / 2 * sqrt(2.0))
                    b0 = a * ((a + 1) + (a - 1) * cw + t); b1 = -2 * a * ((a - 1) + (a + 1) * cw); b2 = a * ((a + 1) + (a - 1) * cw - t)
                    a0 = (a + 1) - (a - 1) * cw + t; a1 = 2 * ((a - 1) - (a + 1) * cw); a2 = (a + 1) - (a - 1) * cw - t
                }
            }
            return Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
        }
    }
}

/** Immutable DSP target derived from [SoundSettings]; computed off the audio thread. */
internal class SoundTarget(val bands: List<Biquad>, val leftGain: Double, val rightGain: Double, val headroom: Double, val loudnessGain: Double) {
    companion object {
        fun from(settings: SoundSettings, sampleRate: Int): SoundTarget {
            val s = settings.sanitized()
            val bands = SoundBands.all.mapIndexed { i, band ->
                if (s.enabled) Biquad.design(band, s.gainsDb[i], sampleRate) else Biquad.IDENTITY
            }
            // Headroom: only the combined boost above 0 dB is compensated, so flat or cut-only curves keep unity gain.
            var peak = 1.0
            val top = min(20_000.0, sampleRate * 0.45)
            if (bands.any { !it.isIdentity }) for (i in 0..96) {
                val hz = 20.0 * (top / 20.0).pow(i / 96.0)
                peak = max(peak, bands.fold(1.0) { acc, b -> acc * b.magnitude(hz, sampleRate) })
            }
            val b = s.balance.toDouble()
            return SoundTarget(bands, if (b > 0) 1 - b else 1.0, if (b < 0) 1 + b else 1.0, 1 / peak, 10.0.pow(s.loudnessLevel * 2.0 / 20.0))
        }
    }
}

/**
 * Pure PCM16 kernel: five-band EQ (per-channel biquad state), balance and headroom, with ~20 ms
 * coefficient/gain ramps so setting changes do not click.
 *
 * Mono input is expanded to dual-mono stereo so balance works. Stereo gets balance (attenuation only).
 * Layouts with more than two channels keep their channel count; the EQ runs on every channel but
 * balance is not applied because the speaker layout is unknown.
 *
 * [setSettings] may be called from any thread; [process] and [reset] belong to the audio thread.
 */
class SoundDsp(val sampleRate: Int, val inChannels: Int, settings: SoundSettings = SoundSettings()) {
    val outChannels = if (inChannels == 1) 2 else inChannels
    private val bandCount = SoundBands.COUNT
    private val rampFrames = max(1, sampleRate / 50)

    @Volatile private var pending: SoundTarget = SoundTarget.from(settings, sampleRate)
    private var applied: SoundTarget = pending

    // Live (possibly mid-ramp) values; layout per band: b0 b1 b2 a1 a2.
    private val coef = DoubleArray(bandCount * 5)
    private val goal = DoubleArray(bandCount * 5)
    private val step = DoubleArray(bandCount * 5)
    private val active = BooleanArray(bandCount)
    private val state = DoubleArray(outChannels * bandCount * 2) // z1, z2 per channel/band
    private var gainL = 0.0; private var gainR = 0.0; private var gainGoalL = 0.0; private var gainGoalR = 0.0
    private var gainStepL = 0.0; private var gainStepR = 0.0
    private var common = 1.0; private var commonGoal = 1.0; private var commonStep = 0.0
    private var loudness = pending.loudnessGain
    private var loudnessStep = 0.0
    private var ramp = 0

    init { snap(pending) }

    fun setSettings(settings: SoundSettings) { pending = SoundTarget.from(settings, sampleRate) }

    /** Clears filter memory (seek/flush) and jumps to the latest settings without ramping. */
    fun reset() { state.fill(0.0); applied = pending; snap(applied) }

    private fun load(t: SoundTarget, out: DoubleArray) = t.bands.forEachIndexed { i, b ->
        out[i * 5] = b.b0; out[i * 5 + 1] = b.b1; out[i * 5 + 2] = b.b2; out[i * 5 + 3] = b.a1; out[i * 5 + 4] = b.a2
    }

    private fun snap(t: SoundTarget) {
        loudness = t.loudnessGain; loudnessStep = 0.0
        load(t, coef); load(t, goal); step.fill(0.0); ramp = 0
        for (i in 0 until bandCount) active[i] = !t.bands[i].isIdentity
        gainL = t.leftGain * t.headroom; gainR = t.rightGain * t.headroom; common = t.headroom
        gainGoalL = gainL; gainGoalR = gainR; commonGoal = common; gainStepL = 0.0; gainStepR = 0.0; commonStep = 0.0
    }

    private fun retarget(t: SoundTarget) {
        applied = t
        loudnessStep = (t.loudnessGain - loudness) / rampFrames
        load(t, goal)
        for (i in coef.indices) step[i] = (goal[i] - coef[i]) / rampFrames
        for (i in 0 until bandCount) active[i] = true // ramping bands run until the ramp lands
        gainGoalL = t.leftGain * t.headroom; gainGoalR = t.rightGain * t.headroom; commonGoal = t.headroom
        gainStepL = (gainGoalL - gainL) / rampFrames; gainStepR = (gainGoalR - gainR) / rampFrames
        commonStep = (commonGoal - common) / rampFrames
        ramp = rampFrames
    }

    private fun finishRamp() {
        loudness = applied.loudnessGain; loudnessStep = 0.0
        goal.copyInto(coef); step.fill(0.0)
        gainL = gainGoalL; gainR = gainGoalR; common = commonGoal; gainStepL = 0.0; gainStepR = 0.0; commonStep = 0.0
        for (i in 0 until bandCount) if (applied.bands[i].isIdentity) {
            active[i] = false
            for (c in 0 until outChannels) { state[(c * bandCount + i) * 2] = 0.0; state[(c * bandCount + i) * 2 + 1] = 0.0 }
        }
    }

    /**
     * Consumes all whole frames of 16-bit PCM from [input] and writes the processed frames to
     * [output], which needs room for `frames * outChannels * 2` bytes. Both buffers share the byte
     * order the caller set. Allocation-free.
     */
    fun process(input: ByteBuffer, output: ByteBuffer) {
        val p = pending
        if (p !== applied) retarget(p)
        val frames = input.remaining() / (2 * inChannels)
        // Identity bands have no live filter state after snap/finishRamp. Keep the full
        // kernel throughout transitions, including the final frame of their gain ramp.
        if (ramp == 0 && active.none { it } && gainL == 1.0 && gainR == 1.0 && common == 1.0 && loudness == 1.0) {
            if (inChannels != 1 && input.order() == output.order()) {
                val limit = input.limit()
                try {
                    input.limit(input.position() + frames * 2 * inChannels)
                    output.put(input)
                } finally {
                    input.limit(limit)
                }
            } else {
                // Sample access preserves values even when the two buffer orders differ.
                repeat(frames) {
                    repeat(inChannels) {
                        val sample = input.getShort()
                        output.putShort(sample)
                        if (inChannels == 1) output.putShort(sample)
                    }
                }
            }
            input.position(input.limit())
            return
        }
        val mono = inChannels == 1
        val stereo = outChannels == 2
        for (f in 0 until frames) {
            if (ramp > 0) {
                for (i in coef.indices) coef[i] += step[i]
                loudness += loudnessStep
                gainL += gainStepL; gainR += gainStepR; common += commonStep
                if (--ramp == 0) finishRamp()
            }
            val first = input.getShort().toDouble()
            for (c in 0 until outChannels) {
                // Mono repeats its single sample on both output channels.
                var x = if (mono || c == 0) first else input.getShort().toDouble()
                var base = c * bandCount * 2
                for (b in 0 until bandCount) {
                    if (active[b]) {
                        val k = b * 5
                        val y = coef[k] * x + state[base]
                        state[base] = coef[k + 1] * x - coef[k + 3] * y + state[base + 1]
                        state[base + 1] = coef[k + 2] * x - coef[k + 4] * y
                        x = y
                    }
                    base += 2
                }
                val g = if (stereo) (if (c == 0) gainL else gainR) else common
                val sample = x * g
                val v = Math.round(if (loudness == 1.0) sample else loudnessBoost(sample, loudness))
                output.putShort((if (v > 32767) 32767 else if (v < -32768) -32768 else v.toInt()).toShort())
            }
        }
        input.position(input.limit())
    }

    companion object {
        /**
         * Bounded soft saturation: quiet samples approach the selected makeup gain, while peaks
         * approach full scale smoothly. The curve becomes identity as gain approaches one, so
         * the existing setting ramp also joins Off continuously. Silence stays silent; no AGC pumps.
         */
        internal fun loudnessBoost(sample: Double, gain: Double): Double {
            val magnitude = (abs(sample) / 32768.0).coerceAtMost(1.0)
            val shaped = magnitude * gain / (1 + (gain - 1) * magnitude)
            return Math.copySign(shaped * 32768.0, sample).coerceIn(-32768.0, 32767.0)
        }

        /** Combined EQ response in dB at [hz] for [settings] (ignores balance and headroom). */
        fun responseDb(settings: SoundSettings, hz: Double, sampleRate: Int): Double {
            val t = SoundTarget.from(settings, sampleRate)
            return 20 * log10(t.bands.fold(1.0) { acc, b -> acc * b.magnitude(hz, sampleRate) })
        }
    }
}
