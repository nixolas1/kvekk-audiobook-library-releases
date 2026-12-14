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
    @Test fun sleepBookClockMapsTrimmedChapterTitlesAndPreservesFirstNonBlank() {
        val clock = SleepBookClock(
            listOf(60_000, 90_000),
            listOf(
                AudioChapter("   ", 0, 0, 60_000),
                AudioChapter("  Chapter 1  ", 0, 0, 60_000),
                AudioChapter("Duplicate Title", 0, 0, 60_000),
                AudioChapter("Chapter 2", 1, 0, null),
            ),
        )
        assertEquals(listOf(60_000L, 150_000L), clock.chapterEnds)
        assertEquals(mapOf(60_000L to "Chapter 1", 150_000L to "Chapter 2"), clock.chapterTitles)
    }
    @Test fun buildUpcomingChaptersComputesRemainingNextDurationSpeedAndTitles() {
        val ends = listOf(60_000L, 180_000L, 360_000L, 600_000L)
        val titles = mapOf(
            60_000L to "Ch 1",
            180_000L to "Ch 2",
            360_000L to "  Ch 3  ",
            600_000L to "   ",
        )
        val atNormal = buildUpcomingChapters(90_000L, ends, 1f, titles)
        assertEquals(
            listOf(
                SleepChapterOption(1, 180_000L, 90L, 90L, "Ch 2"),
                SleepChapterOption(2, 360_000L, 270L, 180L, "Ch 3"),
                SleepChapterOption(3, 600_000L, 510L, 240L, null),
            ),
            atNormal,
        )
        val atFast = buildUpcomingChapters(90_000L, ends, 1.5f, titles)
        assertEquals(
            listOf(
                SleepChapterOption(1, 180_000L, 60L, 60L, "Ch 2"),
                SleepChapterOption(2, 360_000L, 180L, 120L, "Ch 3"),
                SleepChapterOption(3, 600_000L, 340L, 160L, null),
            ),
            atFast,
        )
        assertTrue(buildUpcomingChapters(600_000L, ends, 1f, titles).isEmpty())
    }
    @Test fun buildUpcomingChaptersCapsAtMaxCount() {
        val ends = (1..30).map { it * 60_000L }
        val capped = buildUpcomingChapters(0L, ends, 1f)
        assertEquals(MAX_SLEEP_CHAPTER_OPTIONS, capped.size)
        assertEquals(1, capped.first().chaptersAhead)
        assertEquals(60_000L, capped.first().endPositionMs)
        assertEquals(MAX_SLEEP_CHAPTER_OPTIONS, capped.last().chaptersAhead)
        assertEquals(MAX_SLEEP_CHAPTER_OPTIONS * 60_000L, capped.last().endPositionMs)
        assertEquals(5, buildUpcomingChapters(0L, ends, 1f, maxCount = 5).size)
        assertTrue(buildUpcomingChapters(0L, ends, 1f, maxCount = 0).isEmpty())
    }
}
