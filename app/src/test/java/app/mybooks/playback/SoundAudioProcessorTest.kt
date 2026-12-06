package app.mybooks.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SoundAudioProcessorTest {
    private fun bytes(vararg v: Int) = ByteBuffer.allocate(v.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { b -> v.forEach { b.putShort(it.toShort()) } }.flip() as ByteBuffer
    private fun shorts(b: ByteBuffer) = ShortArray(b.remaining() / 2).also { b.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }

    @Test fun monoPcmBecomesStereoAndStereoKeepsItsFormat() {
        val p = SoundAudioProcessor()
        val out = p.configure(AudioFormat(44100, 1, C.ENCODING_PCM_16BIT))
        assertEquals(2, out.channelCount); assertEquals(44100, out.sampleRate)
        p.flush(); assertTrue(p.isActive)
        p.queueInput(bytes(100, -200, 300))
        assertEquals(listOf<Short>(100, 100, -200, -200, 300, 300), shorts(p.output).toList())
        val s = SoundAudioProcessor()
        assertEquals(2, s.configure(AudioFormat(48000, 2, C.ENCODING_PCM_16BIT)).channelCount)
    }

    @Test fun nonSixteenBitInputIsLeftAlone() {
        for (encoding in listOf(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_8BIT)) {
            val p = SoundAudioProcessor()
            p.configure(AudioFormat(44100, 2, encoding)); p.flush()
            assertFalse("encoding $encoding", p.isActive)
        }
    }

    @Test fun balanceFromLiveSettingsAppliesAfterFlush() {
        val p = SoundAudioProcessor()
        p.configure(AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)); p.flush()
        p.setSettings(SoundSettings(balance = -1f))
        p.flush() // seek: fresh kernel snaps to the live setting
        p.queueInput(bytes(1000, 1000, -1000, -1000))
        assertEquals(listOf<Short>(1000, 0, -1000, 0), shorts(p.output).toList())
    }

    @Test fun flushDropsFilterMemoryAndReconfigureSwitchesFormat() {
        val p = SoundAudioProcessor()
        p.setSettings(SoundSettings(enabled = true, gainsDb = listOf(12f, 0f, 0f, 0f, 0f)))
        p.configure(AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)); p.flush()
        p.queueInput(ByteBuffer.allocate(4000).order(ByteOrder.LITTLE_ENDIAN).also { b -> repeat(1000) { b.putShort(9000) } }.flip() as ByteBuffer)
        p.output
        p.flush()
        p.queueInput(bytes(0, 0, 0, 0))
        assertTrue("silence after seek is silent", shorts(p.output).all { it.toInt() == 0 })
        // Switch from stereo to mono mid-session.
        assertEquals(2, p.configure(AudioFormat(22050, 1, C.ENCODING_PCM_16BIT)).channelCount)
        p.flush()
        p.queueInput(bytes(0, 0))
        assertEquals(8, p.output.remaining()) // 2 mono frames -> 2 stereo frames
    }
}
