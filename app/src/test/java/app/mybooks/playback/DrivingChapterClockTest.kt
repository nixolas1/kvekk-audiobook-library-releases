package app.mybooks.playback

import org.junit.Assert.*
import org.junit.Test

class DrivingChapterClockTest {
    @Test fun `chapter presentation and seek leave source track time explicit`() {
        val clock = drivingChapterClock(AudioChapter("Two", 1, 10_000, 30_000), 1, 15_000,
            60_000, listOf(40_000, 60_000))!!
        assertEquals(5_000L, clock.positionMs)
        assertEquals(20_000L, clock.durationMs)
        assertEquals(55, clock.bookPercent)
        assertEquals(10_000L, clock.trackPosition(-100))
        assertEquals(22_000L, clock.trackPosition(12_000))
        assertEquals(30_000L, clock.trackPosition(Long.MAX_VALUE))
    }
    @Test fun `next embedded boundary precedes track duration when end is missing`() {
        val clock = drivingChapterClock(AudioChapter("One", 0, 10_000, null), 0, 25_000,
            100_000, listOf(100_000), nextChapterStartMs = 30_000)!!
        assertEquals(20_000L, clock.durationMs)
        assertEquals(15_000L, clock.positionMs)
    }
    @Test fun `unknown total omits book percentage and unknown chapter end has no pretend duration`() {
        assertNull(drivingChapterClock(AudioChapter("One", 0, 0, 10_000), 0, 1000,
            10_000, listOf(10_000, 0))!!.bookPercent)
        assertNull(drivingChapterClock(AudioChapter("One", 0, 0, null), 0, 1000, 0, listOf(0)))
        assertNull(drivingChapterClock(AudioChapter("One", 1, 0, 1000), 0, 0, 1000, listOf(1000)))
    }
}
