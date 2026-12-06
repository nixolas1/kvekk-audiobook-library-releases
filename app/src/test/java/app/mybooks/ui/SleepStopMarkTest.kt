package app.mybooks.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.material3.lightColorScheme
import app.mybooks.playback.SleepTarget
import org.junit.Assert.*
import org.junit.Test

class SleepStopMarkTest {
    @Test fun minuteTimerProjectsWallClockAtPlaybackSpeed() {
        assertEquals(600_000L + 300_000L * 2, sleepStopPositionMs(SleepTarget.Minutes(20), 300, 600_000, 2f))
        assertEquals(600_000L + 300_000L, sleepStopPositionMs(SleepTarget.Minutes(20), 300, 600_000, 1f))
        assertEquals(600_000L + 150_000L, sleepStopPositionMs(SleepTarget.Minutes(20), 300, 600_000, .5f))
    }

    @Test fun chapterTimerUsesItsBookPositionAndUnknownInputsGiveNoStop() {
        assertEquals(5_000_000L, sleepStopPositionMs(SleepTarget.ChapterEnd(5_000_000), 90, 100, 1.5f))
        assertNull(sleepStopPositionMs(SleepTarget.Minutes(10), null, 0, 1f))
        assertNull(sleepStopPositionMs(null, 60, 0, 1f))
        assertNull(sleepStopPositionMs(SleepTarget.Minutes(10), 60, null, 1f))
        assertNull(sleepStopPositionMs(SleepTarget.Minutes(10), 60, 0, 0f))
        assertNull(sleepStopPositionMs(SleepTarget.Minutes(10), 60, 0, Float.NaN))
    }

    @Test fun stopInsideChapterShowsDotAndFadeFromThumb() {
        // Chapter starts at book 1,000s, 1,000s long, thumb at 200s, stop at book 1,600s.
        val mark = sleepStopMark(1_600_000, 1_000_000, 200_000, 1_000_000)!!
        assertEquals(.2f, mark.from, 1e-6f)
        assertEquals(.6f, mark.to, 1e-6f)
        assertTrue(mark.stopVisible)
    }

    @Test fun recoveryIsOneMinuteOfListeningScaledBySpeed() {
        assertEquals(60_000L, sleepRecoveryMs(1f))
        assertEquals(120_000L, sleepRecoveryMs(2f))
        assertEquals(30_000L, sleepRecoveryMs(.5f))
        assertEquals(0L, sleepRecoveryMs(0f))
        assertEquals(0L, sleepRecoveryMs(Float.NaN))
        // 1,000s chapter, stop at 600s: one minute at 2x is 120s of timeline, so full opacity returns at 0.72.
        val mark = sleepStopMark(1_600_000, 1_000_000, 200_000, 1_000_000, sleepRecoveryMs(2f))!!
        assertEquals(.6f, mark.to, 1e-6f)
        assertEquals(.72f, mark.recoverTo, 1e-6f)
        assertEquals(.66f, sleepStopMark(1_600_000, 1_000_000, 200_000, 1_000_000, sleepRecoveryMs(1f))!!.recoverTo, 1e-6f)
    }

    @Test fun recoveryPastTimelineEndClipsAndOffscreenStopStaysUnmarked() {
        val nearEnd = sleepStopMark(1_990_000, 1_000_000, 200_000, 1_000_000, 60_000)!!
        assertTrue(nearEnd.stopVisible)
        assertTrue(nearEnd.recoverTo > 1f)
        assertFalse(sleepStopMark(3_000_000, 1_000_000, 200_000, 1_000_000, 60_000)!!.stopVisible)
        assertNull(sleepStopMark(1_100_000, 1_000_000, 200_000, 1_000_000, 60_000))
    }

    @Test fun stopBeyondVisibleTimelineFadesWithoutDot() {
        val mark = sleepStopMark(3_000_000, 1_000_000, 200_000, 1_000_000)!!
        assertEquals(2f, mark.to, 1e-6f)
        assertFalse(mark.stopVisible)
    }

    @Test fun stopBehindThumbOrBeforeChapterShowsNothing() {
        assertNull(sleepStopMark(1_100_000, 1_000_000, 200_000, 1_000_000))
        assertNull(sleepStopMark(500_000, 1_000_000, 0, 1_000_000))
        assertNull(sleepStopMark(null, 1_000_000, 0, 1_000_000))
        assertNull(sleepStopMark(1_500_000, null, 0, 1_000_000))
        assertNull(sleepStopMark(1_500_000, 1_000_000, 0, 0))
    }

    @Test fun miniPlayerOnlyLiftsOffPureBlack() {
        val light = lightColorScheme()
        assertEquals(light.surfaceContainer, light.miniPlayerContainer)
        val black = lightColorScheme(background = Color.Black, surfaceContainer = Color.Black)
        assertNotEquals(Color.Black, black.miniPlayerContainer)
    }
}
