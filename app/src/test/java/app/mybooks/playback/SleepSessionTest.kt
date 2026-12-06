package app.mybooks.playback

import org.junit.Assert.*
import org.junit.Test

class SleepSessionTest {
    @Test fun chapterCountdownFollowsSpeedAndMissingChaptersStayUnavailable() {
        assertEquals(90L, chapterRemainingSeconds(10_000, 100_000, 1f))
        assertEquals(60L, chapterRemainingSeconds(10_000, 100_000, 1.5f))
        assertNull(chapterRemainingSeconds(10_000, null, 1f))
        assertNull(chapterRemainingSeconds(100_000, 100_000, 1f))
    }
    @Test fun onlyConfirmedTimerPauseCreatesSessionAndSnoozeKeepsFirstStart() {
        val tracker = SleepSessionTracker()
        assertNull(tracker.pausedByTimer("book", 50, 100))
        tracker.start("book", 10, false)
        val reason = SleepPauseReason()
        assertFalse(reason.consume(false)) // Manual pause never reaches the session writer.
        reason.expiring(true)
        assertTrue(reason.consume(false))
        assertEquals(LastSleepSession("book", 10, 50, 100), tracker.pausedByTimer("book", 50, 100))
        tracker.start("book", 50, true)
        assertEquals(LastSleepSession("book", 10, 80, 200), tracker.pausedByTimer("book", 80, 200))
        tracker.start("book", 80, false)
        assertEquals(80L, tracker.pausedByTimer("book", 90, 300)?.startMs)
        tracker.clear()
        assertNull(tracker.pausedByTimer("book", 100, 400))
    }
    @Test fun sessionExpiresAt36HoursAndClipsToVisibleChapter() {
        val session = LastSleepSession("book", 10, 90, 1000)
        assertTrue(session.isFresh(1000 + 36 * 60 * 60 * 1000L - 1))
        assertFalse(session.isFresh(1000 + 36 * 60 * 60 * 1000L))
        assertEquals(40L..70L, session.clippedTo(40, 70))
        assertNull(session.clippedTo(100, 200))
        assertEquals(10L, session.startMs)
    }
    @Test fun changingBooksNeverContinuesAnotherBooksSnoozeChain() {
        val tracker = SleepSessionTracker()
        tracker.start("one", 10, false)
        tracker.start("two", 40, true)
        assertNull(tracker.pausedByTimer("one", 60, 100))
        assertEquals(40L, tracker.pausedByTimer("two", 60, 100)?.startMs)
    }
    @Test fun cachedBookClockHandlesChapterBoundaryFinalEndAndUnknownOffsets() {
        val clock = SleepBookClock(listOf(60_000, 90_000), listOf(
            AudioChapter("One", 0, 0, 60_000), AudioChapter("Two", 1, 0, null)))
        assertEquals(listOf(60_000L, 150_000L), clock.chapterEnds)
        assertEquals(60_000L, clock.position(1, 0))
        assertEquals(clock.chapterEnds.last(), clock.position(1, 90_000))
        assertNull(clock.position(-1, 0))
        assertNull(clock.position(2, 0))
        val unknown = SleepBookClock(listOf(0, 90_000), listOf(AudioChapter("Two", 1, 0, 90_000)))
        assertNull(unknown.position(1, 5))
        assertTrue(unknown.chapterEnds.isEmpty())
    }
    @Test fun exactChapterEndStaysReturnableUntilSubsequentResumeOrCompletion() {
        val session = LastSleepSession("book", 10, 90, 1_000)
        assertFalse(shouldClearSleepSession(session, "book", 90, listOf(90), false, false, 1_001))
        assertTrue(shouldClearSleepSession(session, "book", 90, listOf(90), false, true, 1_001))
        assertFalse(shouldClearSleepSession(session, "book", 80, listOf(90), false, true, 1_001))
        assertTrue(shouldClearSleepSession(session, "book", 91, listOf(90), true, false, 1_001))
        assertFalse(shouldClearSleepSession(session, "other", 90, listOf(90), false, true, 1_001))
    }
    @Test fun mediaClockTargetsKeepExactFileEndOnPrecedingTrackAndSupportEmbeddedChapters() {
        val chapters = listOf(AudioChapter("One", 0, 0, 4_000), AudioChapter("Two", 1, 0, 4_000))
        val clock = SleepBookClock(listOf(4_000, 4_000), chapters)
        assertEquals(0 to 4_000L, clock.boundary(4_000))
        assertEquals(1 to 4_000L, clock.boundary(8_000))
        assertEquals(0 to 2_000L, clock.boundary(2_000))
        assertNull(clock.boundary(0))
        assertNull(clock.boundary(9_000))
        val preparing = SleepBookClock(listOf(4_000, -1), chapters)
        assertEquals(1 to 4_000L, preparing.boundary(8_000))
    }
}
