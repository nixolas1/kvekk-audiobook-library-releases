package app.mybooks.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ConfirmedOutputClockTest {
    @Test fun bufferingAndUnconfirmedPlaybackNeverAccumulateListening() {
        val clock = ConfirmedOutputClock()
        assertEquals(0, clock.sample("book", true, 1000))
        assertEquals(0, clock.sample("book", true, 2000))
        clock.confirm("book")
        assertEquals(0, clock.sample("book", false, 3000))
        assertEquals(0, clock.sample("book", true, 4000))
        assertEquals(1000, clock.sample("book", true, 5000))
    }
    @Test fun seekPauseAndBookSwitchCannotBecomeListeningTime() {
        val clock = ConfirmedOutputClock()
        clock.confirm("book")
        clock.sample("book", true, 1000)
        clock.breakInterval() // A seek can jump hours; only fresh output samples resume the clock.
        assertEquals(0, clock.sample("book", true, 2000))
        assertEquals(1000, clock.sample("book", true, 3000))
        assertEquals(0, clock.sample("book", false, 4000))
        assertEquals(0, clock.sample("book", true, 100_000))
        assertEquals(0, clock.sample("other", true, 101_000))
        clock.reset() // A new output epoch requires real AudioTrack confirmation again.
        assertFalse(clock.isConfirmed("book"))
        assertEquals(0, clock.sample("book", true, 102_000))
    }
    @Test fun doubleSpeedPreservesActualMediaStartAndWallListeningTime() {
        val clock = ConfirmedOutputClock()
        clock.confirm("book")
        assertEquals(null, clock.sampleInterval("book", true, 1000, 0, 120_000, 50_000))
        val interval = clock.sampleInterval("book", true, 2000, 0, 122_000, 51_000)!!
        assertEquals(1000, interval.listenedMs)
        assertEquals(120_000, interval.startPosition)
        assertEquals(50_000, interval.startedAt)
    }
    @Test fun seekStartsNewIntervalAtObservedDestinationWithoutCountingJump() {
        val clock = ConfirmedOutputClock()
        clock.confirm("book")
        clock.sampleInterval("book", true, 1000, 0, 120_000, 50_000)
        clock.breakInterval()
        assertEquals(null, clock.sampleInterval("book", true, 2000, 1, 300_000, 51_000))
        val interval = clock.sampleInterval("book", true, 3000, 1, 303_000, 52_000)!!
        assertEquals(1000, interval.listenedMs)
        assertEquals(1, interval.startTrack)
        assertEquals(300_000, interval.startPosition)
        assertEquals(51_000, interval.startedAt)
    }
}
