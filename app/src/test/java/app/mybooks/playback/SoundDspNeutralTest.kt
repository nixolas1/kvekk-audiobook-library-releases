package app.mybooks.playback

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundDspNeutralTest {
    private fun input(values: List<Int>, order: ByteOrder = ByteOrder.LITTLE_ENDIAN): ByteBuffer =
        ByteBuffer.allocate(values.size * 2).order(order).apply {
            values.forEach { putShort(it.toShort()) }
            flip()
        }

    private fun process(dsp: SoundDsp, values: List<Int>): List<Int> {
        val output = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        dsp.process(input(values), output)
        output.flip()
        return List(output.remaining() / 2) { output.short.toInt() }
    }

    @Test fun neutralCopiesEveryPcm16ValueAndDuplicatesMono() {
        val values = (-32768..32767).toList()
        assertEquals(values, process(SoundDsp(48000, 2), values))
        assertEquals(values.flatMap { listOf(it, it) }, process(SoundDsp(48000, 1), values))
    }

    @Test fun copyRespectsPositionsLimitsWholeFramesAndByteOrders() {
        for (channels in listOf(1, 2, 6)) for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val values = List(channels * 2) { it * 2000 - 5000 }
            val source = input(listOf(123) + values + listOf(456))
            source.position(2)
            // Include an incomplete final sample; it must never reach the output.
            source.limit(source.limit() - 1)
            val output = ByteBuffer.allocate(128).order(order)
            output.position(4)
            SoundDsp(48000, channels).process(source, output)
            val expected = if (channels == 1) values.flatMap { listOf(it, it) } else values
            assertEquals(4 + expected.size * 2, output.position())
            assertEquals(source.limit(), source.position())
            output.flip(); output.position(4)
            assertEquals(expected, List(expected.size) { output.short.toInt() })
        }
    }

    @Test fun emptyAndIncompleteFramesProduceNoOutput() {
        for (size in 0..3) {
            val source = ByteBuffer.allocate(size)
            val output = ByteBuffer.allocate(0)
            SoundDsp(48000, 2).process(source, output)
            assertEquals(size, source.position())
            assertEquals(0, output.position())
        }
    }

    @Test fun directReadOnlyInputCopiesIntoDirectOutput() {
        val values = listOf(-32768, 32767, -1, 0)
        val source = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        values.forEach { source.putShort(it.toShort()) }
        source.flip()
        val readOnly = source.asReadOnlyBuffer().order(ByteOrder.nativeOrder())
        val output = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        SoundDsp(48000, 2).process(readOnly, output)
        assertEquals(8, readOnly.position())
        output.flip()
        assertEquals(values, List(4) { output.short.toInt() })
    }

    @Test fun liveBalanceRampsBothDirectionsBeforeReturningToExactCopy() {
        val dsp = SoundDsp(1000, 2)
        assertEquals(listOf(10000, 10000), process(dsp, listOf(10000, 10000)))
        dsp.setSettings(SoundSettings(balance = 1f))
        val fade = process(dsp, List(40) { 10000 })
        assertEquals(9500, fade[0])
        assertEquals(0, fade[38])
        assertTrue(fade.filterIndexed { i, _ -> i % 2 == 1 }.all { it == 10000 })
        dsp.setSettings(SoundSettings())
        val restore = process(dsp, List(40) { 10000 })
        assertEquals(500, restore[0])
        assertEquals(10000, restore[38])
        assertEquals(listOf(-32768, 32767), process(dsp, listOf(-32768, 32767)))
    }

    @Test fun filtersAndLoudnessStayActiveAndResetClearsFilterMemory() {
        val eq = SoundSettings(enabled = true, gainsDb = listOf(12f, 0f, 0f, 0f, 0f))
        val dsp = SoundDsp(48000, 2, eq)
        process(dsp, listOf(10000, 10000))
        assertTrue(process(dsp, List(20) { 0 }).any { it != 0 })
        dsp.reset()
        assertTrue(process(dsp, List(20) { 0 }).all { it == 0 })
        dsp.setSettings(SoundSettings())
        process(dsp, List(1920) { 0 }) // Complete the 20 ms transition.
        assertEquals(listOf(-32768, 32767), process(dsp, listOf(-32768, 32767)))
        val boosted = SoundDsp(48000, 2, SoundSettings(loudnessLevel = 2))
        assertTrue(process(boosted, listOf(1000, 1000)).all { it > 1000 })
    }
}
