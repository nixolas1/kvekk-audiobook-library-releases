package app.mybooks.playback

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundDspTest {
    private val rate = 44_100

    private fun sine(hz: Double, seconds: Double, amp: Double = 8000.0, phase: Double = 0.0) =
        ShortArray((rate * seconds).toInt()) { (amp * sin(2 * PI * hz * it / rate + phase)).toInt().toShort() }

    /** Interleaves per-channel signals into 16-bit little-endian frames. */
    private fun interleave(vararg ch: ShortArray): ByteBuffer {
        val b = ByteBuffer.allocate(ch[0].size * ch.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in ch[0].indices) for (c in ch) b.putShort(c[i])
        return b.flip() as ByteBuffer
    }

    /** Runs [input] through [dsp] in odd-sized blocks and returns the de-interleaved output channels. */
    private fun run(dsp: SoundDsp, input: ByteBuffer, block: Int = 997): Array<ShortArray> {
        val inFrameBytes = 2 * dsp.inChannels
        val total = input.remaining() / inFrameBytes
        val out = Array(dsp.outChannels) { ShortArray(total) }
        var done = 0
        while (done < total) {
            val n = minOf(block, total - done)
            val slice = input.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            slice.position(done * inFrameBytes); slice.limit((done + n) * inFrameBytes)
            val o = ByteBuffer.allocate(n * dsp.outChannels * 2).order(ByteOrder.LITTLE_ENDIAN)
            dsp.process(slice, o)
            assertEquals("input fully consumed", slice.limit(), slice.position())
            o.flip()
            for (i in 0 until n) for (c in 0 until dsp.outChannels) out[c][done + i] = o.getShort()
            done += n
        }
        return out
    }

    private fun rms(x: ShortArray, from: Int = rate / 2): Double {
        var s = 0.0
        for (i in from until x.size) s += x[i].toDouble() * x[i]
        return sqrt(s / (x.size - from))
    }

    private fun db(ratio: Double) = 20 * log10(ratio)

    /** Gain in dB of a steady tone through a stereo EQ-only pipeline, measured on the output signal. */
    private fun toneGainDb(settings: SoundSettings, hz: Double): Double {
        val s = sine(hz, 1.5)
        val out = run(SoundDsp(rate, 2, settings), interleave(s, s))
        return db(rms(out[0]) / rms(s))
    }

    private fun eq(vararg gains: Float) = SoundSettings(enabled = true, gainsDb = gains.toList())
    private fun band(index: Int, db: Float) = eq(*FloatArray(5) { if (it == index) db else 0f })

    @Test fun fiveLoudnessLevelsRaiseQuietSpeechAndKeepPeaksBounded() {
        val quiet = sine(900.0, 1.0, amp = 1200.0)
        var previous = rms(quiet)
        for (level in 1..5) {
            val out = run(SoundDsp(rate, 2, SoundSettings(loudnessLevel = level)), interleave(quiet, quiet))[0]
            val measured = rms(out)
            assertTrue("level $level increases quiet speech", measured > previous)
            previous = measured
            val gain = Math.pow(10.0, level * 2.0 / 20.0)
            var last = 0.0
            for (input in 0..32768) {
                val shaped = SoundDsp.loudnessBoost(input.toDouble(), gain)
                assertTrue(shaped.isFinite() && shaped >= last && shaped <= 32767.0)
                assertTrue(SoundDsp.loudnessBoost(-input.toDouble(), gain) >= -32768.0)
                last = shaped
            }
            assertEquals(0.0, SoundDsp.loudnessBoost(0.0, gain), 0.0)
        }
    }

    @Test fun loudnessOffTransitionIsRampedAndReturnsToExactBypass() {
        val dsp = SoundDsp(rate, 2)
        val constant = ShortArray(rate / 10) { 4000 }
        dsp.setSettings(SoundSettings(loudnessLevel = 5))
        val raised = run(dsp, interleave(constant, constant))[0]
        assertTrue(raised.first() > 4000 && raised.first() < 4050)
        assertTrue(raised.last() > 8000)
        dsp.setSettings(SoundSettings())
        val restored = run(dsp, interleave(constant, constant))[0]
        assertEquals(4000, restored.last().toInt())
        assertTrue((1 until restored.size).all { kotlin.math.abs(restored[it].toInt() - restored[it - 1].toInt()) < 50 })
    }

    @Test fun flatSettingsAreBitExactIdentity() {
        val noise = java.util.Random(7)
        val l = ShortArray(20_000) { (noise.nextInt(65536) - 32768).toShort() }
        val r = ShortArray(20_000) { (noise.nextInt(65536) - 32768).toShort() }
        val out = run(SoundDsp(rate, 2), interleave(l, r))
        assertArrayEquals(l, out[0]); assertArrayEquals(r, out[1])
    }

    @Test fun disabledEqIgnoresBandGainsButStillBalances() {
        val s = sine(1000.0, 1.0)
        val settings = SoundSettings(enabled = false, gainsDb = List(5) { 12f }, balance = 0.5f)
        val out = run(SoundDsp(rate, 2, settings), interleave(s, s))
        assertEquals(0.0, db(rms(out[0], 100) / rms(s, 100)) - db(0.5), 0.05) // left = 1 - 0.5
        assertArrayEquals(s, out[1])
    }

    @Test fun bassBoostRaisesLowTonesNotHighOnes() {
        val settings = band(0, 12f)
        assertEquals(12.0, toneGainDb(settings, 40.0) - headroomDb(settings), 1.0)
        assertTrue(abs(toneGainDb(settings, 6000.0) - headroomDb(settings)) < 0.5)
    }

    @Test fun bassCutLowersLowTonesNotHighOnes() {
        val settings = band(0, -12f)
        assertEquals(-12.0, toneGainDb(settings, 40.0), 1.0)
        assertTrue(abs(toneGainDb(settings, 6000.0)) < 0.5)
    }

    @Test fun trebleCutLowersHighTonesNotLowOnes() {
        val settings = band(4, -12f)
        assertEquals(-12.0, toneGainDb(settings, 18_000.0), 1.5)
        assertTrue(abs(toneGainDb(settings, 200.0)) < 0.5)
    }

    @Test fun peakBandsHitTheirGainAtCentreAndLeaveFarTonesAlone() {
        for ((i, centre) in listOf(1 to 500.0, 2 to 1500.0, 3 to 4000.0)) {
            val cut = band(i, -9f)
            assertEquals("centre cut band $i", -9.0, toneGainDb(cut, centre), 0.3)
            assertTrue("far from band $i", abs(toneGainDb(cut, centre / 16)) < 0.7)
            val boost = band(i, 6f)
            assertEquals("centre boost band $i", 6.0, toneGainDb(boost, centre) - headroomDb(boost), 0.3)
        }
    }

    @Test fun measuredResponseMatchesAnalyticCurveAcrossFrequencies() {
        val settings = eq(-6f, 4f, -3f, 5f, -8f)
        val peak = (0..200).maxOf { SoundDsp.responseDb(settings, 20 * Math.pow(1000.0, it / 200.0), rate) }
        val headroom = if (peak > 0) -peak else 0.0
        for (hz in listOf(60.0, 150.0, 500.0, 1000.0, 2500.0, 4000.0, 8000.0, 12000.0)) {
            val expected = SoundDsp.responseDb(settings, hz, rate) + headroom
            assertEquals("at $hz Hz", expected, toneGainDb(settings, hz), 0.2)
        }
    }

    @Test fun boostingDoesNotClipFullScaleAudioButFlatDoesNotLowerLevel() {
        val settings = eq(12f, 12f, 12f, 12f, 12f)
        val loud = sine(1500.0, 1.0, amp = 32000.0)
        val out = run(SoundDsp(rate, 2, settings), interleave(loud, loud))
        val peak = out[0].drop(rate / 2).maxOf { abs(it.toInt()) }
        assertTrue("boosted output stays below full scale ($peak)", peak < 32767)
        assertEquals(0.0, headroomDb(SoundSettings()), 0.0)
        assertEquals(0.0, headroomDb(band(0, -12f)), 0.0) // cuts never lower the overall level
    }

    @Test fun bandsAreIndependentOfEachOther() {
        val low = band(0, 12f)
        val both = eq(12f, 0f, 0f, 0f, -12f)
        val a = toneGainDb(low, 60.0) - headroomDb(low)
        val b = toneGainDb(both, 60.0) - headroomDb(both)
        assertEquals(a, b, 0.4)
    }

    @Test fun balanceOnlyAttenuatesTheFarSide() {
        val s = sine(800.0, 1.0)
        for ((balance, left, right) in listOf(Triple(-1f, 1.0, 0.0), Triple(-0.5f, 1.0, 0.5), Triple(0.5f, 0.5, 1.0), Triple(1f, 0.0, 1.0))) {
            val out = run(SoundDsp(rate, 2, SoundSettings(balance = balance)), interleave(s, s))
            assertEquals("left @ $balance", left, rms(out[0], 100) / rms(s, 100), 0.01)
            assertEquals("right @ $balance", right, rms(out[1], 100) / rms(s, 100), 0.01)
            assertTrue(out[0].indices.all { abs(out[0][it].toInt()) <= abs(s[it].toInt()) })
        }
    }

    @Test fun monoIsExpandedToStereoSoBalanceWorks() {
        val s = sine(800.0, 1.0)
        val centred = run(SoundDsp(rate, 1), interleave(s))
        assertEquals(2, centred.size)
        assertArrayEquals(s, centred[0]); assertArrayEquals(s, centred[1])
        val right = run(SoundDsp(rate, 1, SoundSettings(balance = 1f)), interleave(s))
        assertTrue(right[0].all { it.toInt() == 0 })
        assertArrayEquals(s, right[1])
    }

    @Test fun channelsAreFilteredIndependently() {
        val tone = sine(60.0, 1.5)
        val silent = ShortArray(tone.size)
        val out = run(SoundDsp(rate, 2, band(0, -12f)), interleave(tone, silent))
        assertTrue("silent channel stays silent (no crosstalk)", out[1].all { it.toInt() == 0 })
        assertEquals(-12.0, db(rms(out[0]) / rms(tone)), 1.0)
    }

    @Test fun eqRunsOnEveryChannelOfMultichannelAudioAndLeavesBalanceAlone() {
        val tone = sine(60.0, 1.5)
        val quiet = ShortArray(tone.size) { (tone[it] / 4).toShort() }
        val dsp = SoundDsp(rate, 3, band(0, -12f).copy(balance = 1f))
        val out = run(dsp, interleave(tone, quiet, tone))
        assertEquals(3, out.size)
        assertEquals(-12.0, db(rms(out[0]) / rms(tone)), 1.0)
        assertEquals(-12.0, db(rms(out[1]) / rms(quiet)), 1.0)
        assertEquals("balance is ignored beyond stereo", rms(out[0]), rms(out[2]), 1.0)
    }

    @Test fun blockSizeDoesNotChangeTheOutput() {
        val s = sine(300.0, 1.0)
        val settings = eq(5f, -4f, 3f, 2f, -6f)
        val a = run(SoundDsp(rate, 2, settings), interleave(s, s), block = 1)
        val b = run(SoundDsp(rate, 2, settings), interleave(s, s), block = 4096)
        assertArrayEquals(a[0], b[0])
    }

    @Test fun changingSettingsRampsSmoothlyWithoutClicks() {
        val s = sine(500.0, 1.0, amp = 8000.0)
        val dsp = SoundDsp(rate, 2)
        val first = run(dsp, interleave(s.copyOf(rate / 2), s.copyOf(rate / 2)))
        dsp.setSettings(SoundSettings(enabled = true, gainsDb = List(5) { -12f }, balance = -1f))
        val second = run(dsp, interleave(s.copyOfRange(rate / 2, s.size), s.copyOfRange(rate / 2, s.size)))
        val joined = first[1] + second[1]
        // The input sine moves at most ~560 per sample; a click would jump far more than that.
        var maxJump = 0
        for (i in 1 until joined.size) maxJump = maxOf(maxJump, abs(joined[i] - joined[i - 1]))
        assertTrue("max sample step $maxJump", maxJump < 900)
        // Balance -1 is hard left: the right channel fades out, the left stays alive (EQ-cut by 12 dB).
        assertTrue(second[1].takeLast(100).all { it.toInt() == 0 })
        assertTrue(rms(second[0], second[0].size - 2000) in 500.0..3000.0)
    }

    @Test fun returningToFlatRestoresExactIdentity() {
        val s = sine(500.0, 2.0)
        val dsp = SoundDsp(rate, 2, eq(12f, -12f, 6f, -6f, 12f))
        run(dsp, interleave(s.copyOf(rate / 2), s.copyOf(rate / 2)))
        dsp.setSettings(SoundSettings())
        val out = run(dsp, interleave(s.copyOfRange(rate / 2, s.size), s.copyOfRange(rate / 2, s.size)))
        assertArrayEquals(s.copyOfRange(rate / 2, s.size).copyOfRange(rate / 5, rate * 3 / 2), out[0].copyOfRange(rate / 5, rate * 3 / 2))
    }

    @Test fun resetClearsFilterMemoryAndSnapsToCurrentSettings() {
        val settings = band(0, 12f)
        val s = sine(60.0, 0.5, amp = 6000.0)
        val dsp = SoundDsp(rate, 2, settings)
        run(dsp, interleave(s, s))
        dsp.reset()
        val after = run(dsp, interleave(s, s))
        val fresh = run(SoundDsp(rate, 2, settings), interleave(s, s))
        assertArrayEquals("after reset behaves exactly like a new instance", fresh[0], after[0])
        // Silence after a reset must be silent: no tail from before the seek.
        dsp.reset()
        val silence = run(dsp, interleave(ShortArray(500), ShortArray(500)))
        assertTrue(silence[0].all { it.toInt() == 0 })
    }

    @Test fun bandCentresAreClampedBelowNyquistForLowSampleRates() {
        val settings = eq(0f, 0f, 0f, 12f, 12f) // 4 kHz / 8 kHz exceed 8 kHz-rate Nyquist
        val lowRate = 8000
        val s = ShortArray(lowRate * 2) { (6000 * sin(2 * PI * 1000.0 * it / lowRate)).toInt().toShort() }
        val dsp = SoundDsp(lowRate, 2, settings)
        val b = ByteBuffer.allocate(s.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in s) { b.putShort(v); b.putShort(v) }
        b.flip()
        val out = run(dsp, b)
        assertTrue("stable and finite", out[0].all { abs(it.toInt()) <= 32767 })
        assertTrue(rms(out[0], lowRate) > 0 && rms(out[0], lowRate) < 40_000)
        val tail = out[0].copyOfRange(s.size - 400, s.size)
        assertTrue("no runaway growth", tail.maxOf { abs(it.toInt()) } < 32767)
    }

    @Test fun leftoverPartialFrameIsDiscardedNotCarried() {
        val dsp = SoundDsp(rate, 2)
        val b = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN) // 1.5 stereo frames
        val o = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        dsp.process(b, o)
        assertEquals(4, o.position())
        assertEquals(0, b.remaining())
    }

    private fun headroomDb(settings: SoundSettings) = db(SoundTarget.from(settings, rate).headroom)
}
