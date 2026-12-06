package app.mybooks.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResumeRewindTest {
    private var now = 1_000L
    private val tracker = ResumeRewindTracker { now }

    @Test fun `sanitize accepts only the offered choices`() {
        ResumeRewind.OPTIONS.forEach { assertEquals(it, ResumeRewind.sanitize(it)) }
        assertEquals(ResumeRewind.DEFAULT_SECONDS, ResumeRewind.sanitize(7))
        assertEquals(ResumeRewind.DEFAULT_SECONDS, ResumeRewind.sanitize(-5))
    }

    @Test fun `rewinds after a pause of at least ten seconds`() {
        tracker.onPaused(); now += 10_000
        assertEquals(50_000L, tracker.onResume(60_000, 10))
    }

    @Test fun `short pause does not rewind`() {
        tracker.onPaused(); now += 9_999
        assertNull(tracker.onResume(60_000, 10))
    }

    @Test fun `off never rewinds`() {
        tracker.onPaused(); now += 60_000
        assertNull(tracker.onResume(60_000, 0))
    }

    @Test fun `startup and new selection have no pause to rewind from`() {
        now += 60_000
        assertNull(tracker.onResume(60_000, 10))
        tracker.onPaused(); now += 60_000; tracker.onNewSelection()
        assertNull(tracker.onResume(60_000, 10))
    }

    @Test fun `a seek while paused cancels the rewind`() {
        tracker.onPaused(); tracker.onSeek(); now += 60_000
        assertNull(tracker.onResume(60_000, 10))
    }

    @Test fun `a seek while playing does not affect the next pause`() {
        tracker.onSeek(); tracker.onPaused(); now += 20_000
        assertEquals(25_000L, tracker.onResume(30_000, 5))
    }

    @Test fun `rewind stops at the start of the file`() {
        tracker.onPaused(); now += 20_000
        assertEquals(0L, tracker.onResume(4_000, 30))
    }

    @Test fun `nothing to rewind at the very start`() {
        tracker.onPaused(); now += 20_000
        assertNull(tracker.onResume(0, 10))
    }

    @Test fun `repeated pause events keep the first time and one rewind per pause`() {
        tracker.onPaused(); now += 6_000; tracker.onPaused(); now += 6_000
        assertEquals(40_000L, tracker.onResume(45_000, 5))
        assertNull(tracker.onResume(40_000, 5))
    }
}
