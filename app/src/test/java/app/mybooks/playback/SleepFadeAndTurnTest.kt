package app.mybooks.playback

import org.junit.Assert.*
import org.junit.Test

class SleepFadeAndTurnTest {
    @Test fun fadeScalesOverTheConfiguredLength() {
        assertEquals(1f, fadeVolume(60_000, 30), 0f)
        assertEquals(1f, fadeVolume(30_000, 30), 0f)
        assertEquals(.5f, fadeVolume(15_000, 30), 1e-6f)
        assertEquals(0f, fadeVolume(0, 30), 0f)
        assertEquals(.5f, fadeVolume(150_000, 300), 1e-6f)
    }
    @Test fun fadeOffKeepsFullVolume() {
        assertEquals(1f, fadeVolume(5_000, 0), 0f)
        assertEquals(1f, fadeVolume(1, 0), 0f)
    }
    @Test fun snoozeWindowCoversTheFade() {
        assertEquals(30_000L, snoozeWindowMs(0))
        assertEquals(30_000L, snoozeWindowMs(10))
        assertEquals(120_000L, snoozeWindowMs(120))
    }
    @Test fun angleBetweenVectors() {
        assertEquals(0f, angleBetweenDegrees(0f, 0f, 9.8f, 0f, 0f, 3f), 1e-3f)
        assertEquals(90f, angleBetweenDegrees(0f, 0f, 9.8f, 9.8f, 0f, 0f), 1e-3f)
        assertEquals(180f, angleBetweenDegrees(0f, 0f, 9.8f, 0f, 0f, -9.8f), 1e-3f)
        assertEquals(0f, angleBetweenDegrees(0f, 0f, 0f, 1f, 0f, 0f), 0f)
    }
    @Test fun lowPassMovesTowardTheSample() {
        assertEquals(2f, lowPass(0f, 10f), 1e-6f)
        assertEquals(10f, lowPass(10f, 10f), 1e-6f)
    }

    private fun feed(d: TurnDetector, x: Float, y: Float, z: Float, fromMs: Long, toMs: Long, stepMs: Long = 20): Boolean {
        var t = fromMs
        while (t <= toMs) { if (d.onSample(x, y, z, t)) return true; t += stepMs }
        return false
    }

    @Test fun smallTiltsDoNotTrigger() {
        val d = TurnDetector()
        assertFalse(feed(d, 0f, 0f, 9.8f, 0, 500))
        assertFalse(feed(d, 9.8f * .5f, 0f, 9.8f * .87f, 520, 5_000))
    }
    @Test fun flipTriggers() {
        val d = TurnDetector()
        assertFalse(feed(d, 0f, 0f, 9.8f, 0, 500))
        assertTrue(feed(d, 0f, 0f, -9.8f, 520, 5_000))
    }
    @Test fun ninetyDegreeRotationHeldTriggers() {
        val d = TurnDetector(alpha = 0f)
        assertFalse(feed(d, 0f, 0f, 9.8f, 0, 100))
        assertFalse(feed(d, 9.8f, 0f, 0f, 120, 380))
        assertTrue(d.onSample(9.8f, 0f, 0f, 420))
    }
    @Test fun shortSpikeDoesNotTrigger() {
        val d = TurnDetector(alpha = 0f)
        assertFalse(feed(d, 0f, 0f, 9.8f, 0, 100))
        assertFalse(feed(d, 9.8f, 0f, 0f, 120, 300))
        assertFalse(feed(d, 0f, 0f, 9.8f, 320, 2_000))
        assertFalse(feed(d, 9.8f, 0f, 0f, 2_020, 2_200))
    }
    @Test fun smoothingAbsorbsAShortSpike() {
        val d = TurnDetector()
        assertFalse(feed(d, 0f, 0f, 9.8f, 0, 100))
        assertFalse(feed(d, 9.8f, 0f, 0f, 120, 220))
        assertFalse(feed(d, 0f, 0f, 9.8f, 240, 2_000))
    }
    @Test fun resetRecapturesTheReference() {
        val d = TurnDetector()
        feed(d, 0f, 0f, 9.8f, 0, 500)
        assertTrue(feed(d, 0f, 0f, -9.8f, 520, 5_000))
        assertFalse(feed(d, 0f, 0f, -9.8f, 5_020, 8_000))
        d.reset()
        assertFalse(feed(d, 0f, 0f, 9.8f, 8_020, 9_000))
        assertTrue(feed(d, 0f, 0f, -9.8f, 9_020, 14_000))
    }
}
