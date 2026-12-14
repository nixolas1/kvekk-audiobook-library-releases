package app.mybooks.ui

import app.mybooks.playback.SleepChapterOption
import app.mybooks.playback.SleepState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepSheetFormatTest {
    @Test fun formatSleepChapterEstimateRoundsUpAndFormatsHoursAndMinutes() {
        assertEquals("1 min", formatSleepChapterEstimate(0))
        assertEquals("1 min", formatSleepChapterEstimate(1))
        assertEquals("1 min", formatSleepChapterEstimate(60))
        assertEquals("2 min", formatSleepChapterEstimate(61))
        assertEquals("14 min", formatSleepChapterEstimate(840))
        assertEquals("59 min", formatSleepChapterEstimate(3_540))
        assertEquals("1 h", formatSleepChapterEstimate(3_541))
        assertEquals("1 h", formatSleepChapterEstimate(3_600))
        assertEquals("1 h 1 min", formatSleepChapterEstimate(3_601))
        assertEquals("1 h 30 min", formatSleepChapterEstimate(5_400))
        assertEquals("2 h", formatSleepChapterEstimate(7_200))
    }

    @Test fun formatSleepTimeLeftMatchesExpectedCopy() {
        assertEquals("About 14 min left", formatSleepTimeLeft(840))
        assertEquals("About 1 h left", formatSleepTimeLeft(3_600))
        assertEquals("About 1 h 30 min left", formatSleepTimeLeft(5_400))
    }

    @Test fun effectiveSleepChapterOptionsPrefersUpcomingAndFallsBackToSingleChapter() {
        val upcoming = listOf(
            SleepChapterOption(1, 1_800_000L, 840L, 840L, "Chapter 12"),
            SleepChapterOption(2, 3_120_000L, 2_160L, 1_320L, "Chapter 13"),
        )
        val withUpcoming = SleepState(
            chapterEndPositionMs = 999_000L,
            chapterRemainingSeconds = 100L,
            upcomingChapters = upcoming,
        )
        assertEquals(upcoming, effectiveSleepChapterOptions(withUpcoming))

        val fallback = SleepState(chapterEndPositionMs = 1_800_000L, chapterRemainingSeconds = 840L)
        assertEquals(
            listOf(SleepChapterOption(1, 1_800_000L, 840L, 840L, null)),
            effectiveSleepChapterOptions(fallback),
        )

        assertTrue(effectiveSleepChapterOptions(SleepState()).isEmpty())
        assertTrue(effectiveSleepChapterOptions(SleepState(chapterEndPositionMs = 0L, chapterRemainingSeconds = 840L)).isEmpty())
        assertTrue(effectiveSleepChapterOptions(SleepState(chapterEndPositionMs = 1_800_000L, chapterRemainingSeconds = 0L)).isEmpty())
        assertTrue(effectiveSleepChapterOptions(SleepState(chapterEndPositionMs = 1_800_000L, chapterRemainingSeconds = null)).isEmpty())
    }
}
