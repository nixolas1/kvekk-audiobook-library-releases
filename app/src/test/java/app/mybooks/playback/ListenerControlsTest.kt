package app.mybooks.playback

import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.ui.formatPauseSpan
import app.mybooks.ui.formatRewindDuration
import app.mybooks.ui.formatRewindPreview
import app.mybooks.ui.formatRewindShort
import org.junit.Assert.*
import org.junit.Test

class ListenerControlsTest {
    private val profile = ResumeRewindProfile(enabled = true)

    @Test fun `resume rewind grows smoothly and saturates after an hour`() {
        assertEquals(0, profile.secondsFor(9_999L))
        assertEquals(15, profile.secondsFor(10 * 60_000L))
        assertEquals(30, profile.secondsFor(60 * 60_000L))
        assertEquals(30, profile.secondsFor(4 * 60 * 60_000L))
        assertEquals(30, profile.secondsFor(12 * 60 * 60_000L))
        assertEquals(30, profile.secondsFor(24 * 60 * 60_000L))
        assertEquals(30, profile.secondsFor(30 * 24 * 60 * 60_000L))
        assertEquals(0, profile.copy(enabled = false).secondsFor(Long.MAX_VALUE))
    }

    @Test fun `selected pause interval snaps to fifteen minute increments up to twelve hours and scales the curve`() {
        val quick = profile.copy(maxPauseMinutes = 15)
        assertEquals(30, quick.secondsFor(15 * 60_000L))
        assertEquals(profile.secondsFor(30 * 60_000L), quick.secondsFor(7 * 60_000L + 30_000))
        val twelveHours = profile.copy(maxSeconds = 60, maxPauseMinutes = 720)
        assertEquals(0, twelveHours.secondsFor(9_999L))
        assertEquals(1, twelveHours.secondsFor(10_000L))
        assertEquals(8, twelveHours.secondsFor(15 * 60_000L))
        assertEquals(20, twelveHours.secondsFor(60 * 60_000L))
        assertEquals(30, twelveHours.secondsFor(120 * 60_000L))
        assertEquals(60, twelveHours.secondsFor(720 * 60_000L))
        assertEquals(60, twelveHours.secondsFor(24 * 60 * 60_000L))
        val pauses = listOf(10_000L, 60_000L, 15 * 60_000L, 60 * 60_000L,
            3 * 60 * 60_000L, 6 * 60 * 60_000L, 12 * 60 * 60_000L, 24 * 60 * 60_000L)
        assertEquals(pauses.map(twelveHours::secondsFor).sorted(), pauses.map(twelveHours::secondsFor))
        assertEquals(1, profile.copy(maxSeconds = 10, maxPauseMinutes = 720).secondsFor(10_000L))
        assertEquals(0, profile.copy(maxSeconds = 0, maxPauseMinutes = 720).secondsFor(720 * 60_000L))
        assertEquals(60, profile.copy(maxSeconds = 120, maxPauseMinutes = 720).secondsFor(720 * 60_000L))
        assertEquals(10, profile.copy(maxPauseMinutes = 1000).secondsFor(60 * 60_000L))
        assertEquals(30, profile.copy(maxPauseMinutes = 1000).secondsFor(720 * 60_000L))
        assertEquals(30, profile.copy(maxPauseMinutes = 0).secondsFor(15 * 60_000L))
    }

    @Test fun `preview stops and rewind settings formatters cover full range`() {
        assertEquals(listOf(1 to 9, 5 to 20, 15 to 30), ResumeRewindProfile(true, 30, 15).previewStops())
        assertEquals(listOf(1 to 4, 15 to 20, 45 to 30), ResumeRewindProfile(true, 30, 45).previewStops())
        assertEquals(listOf(5 to 10, 15 to 18, 60 to 30), ResumeRewindProfile(true, 30, 60).previewStops())
        assertEquals(listOf(15 to 8, 60 to 20, 720 to 60), ResumeRewindProfile(true, 60, 720).previewStops())
        assertEquals("Off", formatRewindDuration(0))
        assertEquals("1 s", formatRewindDuration(1))
        assertEquals("30 s", formatRewindDuration(30))
        assertEquals("1 min", formatRewindDuration(60))
        assertEquals("10 s", formatRewindShort(10))
        assertEquals("1 min", formatRewindShort(60))
        assertEquals("1 min", formatPauseSpan(1))
        assertEquals("15 min", formatPauseSpan(15))
        assertEquals("45 min", formatPauseSpan(45))
        assertEquals("1 h", formatPauseSpan(60))
        assertEquals("1 h 15 min", formatPauseSpan(75))
        assertEquals("2 h", formatPauseSpan(120))
        assertEquals("12 h", formatPauseSpan(720))
        assertEquals("No automatic rewind while maximum is off.", formatRewindPreview(ResumeRewindProfile(true, 0, 60)))
        assertEquals("After 5 min → 10 s · 15 min → 18 s · 1 h → 30 s", formatRewindPreview(ResumeRewindProfile(true, 30, 60)))
        assertEquals("After 15 min → 8 s · 1 h → 20 s · 12 h → 1 min", formatRewindPreview(ResumeRewindProfile(true, 60, 720)))
    }

    @Test fun `legacy rules migrate to a maximum and invalid rules are ignored`() {
        val custom = ResumeRewindProfile(true, listOf(ResumeRewindRule(15, 5), ResumeRewindRule(90, 20), ResumeRewindRule(-1, 60)))
        assertEquals(20, custom.maxSeconds)
        assertEquals(20, custom.secondsFor(24 * 60 * 60_000L))
    }

    @Test fun `rewind curve stays monotonic and scales with selected maximum`() {
        val smaller = profile.copy(maxSeconds = 15)
        val pauses = listOf(10_000L, 60_000L, 10 * 60_000L, 60 * 60_000L,
            4 * 60 * 60_000L, 12 * 60 * 60_000L, 24 * 60 * 60_000L)
        assertEquals(pauses.map(profile::secondsFor).sorted(), pauses.map(profile::secondsFor))
        assertEquals(15, smaller.secondsFor(24 * 60 * 60_000L))
        assertEquals(15, smaller.secondsFor(Long.MAX_VALUE))
    }

    @Test fun `dynamic tracker does not rewind after selection or deliberate seek`() {
        var now = 0L
        val tracker = ResumeRewindTracker { now }
        tracker.onPaused(); now += 60 * 60_000L
        assertEquals(30_000L, tracker.onResume(60_000, profile))
        assertNull(tracker.onResume(60_000, profile))
        tracker.onPaused(); now += 4 * 60 * 60_000L; tracker.onSeek()
        assertNull(tracker.onResume(60_000, profile))
        tracker.onPaused(); now += 24 * 60 * 60_000L; tracker.onNewSelection()
        assertNull(tracker.onResume(60_000, profile))
    }

    @Test fun `stored pause requires matching book track and nearby position`() {
        val pause = SavedPause("book", 1, 40_000, 1_000)
        val now = 1_000 + 24 * 60 * 60_000L
        assertEquals(10_000L, pause.target("book", 1, 40_000, now, profile))
        assertNull(pause.target("other", 1, 40_000, now, profile))
        assertNull(pause.target("book", 0, 40_000, now, profile))
        assertNull(pause.target("book", 1, 39_000, now, profile))
        assertNull(pause.target("book", 1, 40_000, 500, profile))
    }

    @Test fun `stored pause allows decoder settling up to boundary in either direction`() {
        val pause = SavedPause("book", 0, 40_000, 0)
        val now = 60 * 60_000L
        assertEquals(10_007L, pause.target("book", 0, 40_007, now, profile))
        assertEquals(10_250L, pause.target("book", 0, 40_250, now, profile))
        assertEquals(9_750L, pause.target("book", 0, 39_750, now, profile))
        assertNull(pause.target("book", 0, 40_251, now, profile))
        assertNull(pause.target("book", 0, 39_749, now, profile))
    }

    @Test fun `rewind clamps at beginning for a long pause`() {
        val pause = SavedPause("book", 0, 5_000, 0)
        assertEquals(0L, pause.target("book", 0, 5_000, 24 * 60 * 60_000L, profile))
    }

    @Test fun `manual defaults use twenty seconds back and thirty forward`() {
        assertEquals(20, SeekIntervals().backSeconds)
        assertEquals(30, SeekIntervals().forwardSeconds)
        assertEquals(20, SeekPreference.clean(-1, 20))
        assertEquals(45, SeekPreference.clean(45, 20))
    }

    @Test fun `history remaining includes later files and substitutes measured current length`() {
        val book = Book(title = "Two files", tracks = listOf(AudioTrack("one", "One", 60_000), AudioTrack("two", "Two", 120_000)))
        assertEquals(165_000L, historyRemaining(book, 0, 15_000, 60_000))
        assertEquals(90_000L, historyRemaining(book, 1, 30_000, 0))
        assertEquals(100_000L, historyRemaining(book, 1, 30_000, 130_000))
        assertEquals(0L, historyRemaining(book, 1, 150_000, 120_000))
    }

    @Test fun `history does not claim whole book remaining if a later file length is unknown`() {
        val book = Book(title = "Unknown", tracks = listOf(AudioTrack("one", "One", 60_000), AudioTrack("two", "Two")))
        assertNull(historyRemaining(book, 0, 0, 60_000))
        assertEquals(90_000L, historyRemaining(book, 1, 30_000, 120_000))
        assertNull(historyRemaining(book, -1, 0, 60_000))
    }

    @Test fun `completion requires real final playback and excludes paused and intermediate ends`() {
        assertTrue(isNaturalBookCompletion(true, 1, 2, true, true))
        assertFalse(isNaturalBookCompletion(true, 0, 2, true, true))
        assertFalse(isNaturalBookCompletion(true, 1, 2, false, true))
        assertFalse(isNaturalBookCompletion(true, 1, 2, true, false))
        assertFalse(isNaturalBookCompletion(false, 1, 2, true, true))
        assertFalse(isNaturalBookCompletion(true, -1, 0, true, true))
    }
}
