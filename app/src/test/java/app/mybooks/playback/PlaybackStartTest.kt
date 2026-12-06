package app.mybooks.playback

import androidx.media3.common.Player
import org.junit.Assert.*
import org.junit.Test

class PlaybackStartTest {
    @Test fun terminalStateWinsOverStaleAudioReadiness() {
        assertFalse(playbackLoading(true, true, Player.STATE_ENDED, false))
        assertFalse(playbackLoading(true, true, Player.STATE_READY, true))
        assertTrue(playbackLoading(true, false, Player.STATE_READY, false))
        assertTrue(playbackLoading(false, true, Player.STATE_BUFFERING, false))
        assertFalse(playbackLoading(false, false, Player.STATE_READY, false))
    }

    @Test fun immediateRequestSurvivesOldTimelineAndActualBufferingUntilPlaying() {
        val tracker = PlaybackStartTracker()
        tracker.start("new")
        assertTrue(tracker.loading("old", true, true, Player.STATE_READY, false))
        assertTrue(tracker.loading("new", false, true, Player.STATE_BUFFERING, false))
        assertFalse(tracker.loading("new", true, true, Player.STATE_READY, false))
        assertNull(tracker.pending)
    }
    @Test fun pauseAndStopClearPendingWithoutTimers() {
        val tracker = PlaybackStartTracker()
        tracker.start("book")
        tracker.paused("old")
        assertNotNull(tracker.pending)
        val cancelled = tracker.pending!!
        tracker.paused("book")
        assertFalse(tracker.fail(cancelled.bookId, cancelled.generation))
        assertFalse(tracker.loading("book", false, false, Player.STATE_BUFFERING, false))
        tracker.start("book")
        tracker.loading("book", false, true, Player.STATE_BUFFERING, false)
        assertFalse(tracker.loading("book", false, false, Player.STATE_IDLE, false))
    }
    @Test fun stalePreparationFailureCannotClearAnotherBookOrNewerAttempt() {
        val tracker = PlaybackStartTracker()
        val old = tracker.start("book")
        val current = tracker.start("book")
        assertFalse(tracker.fail(old.bookId, old.generation))
        assertEquals(current, tracker.pending)
        val next = tracker.start("other")
        assertFalse(tracker.fail(current.bookId, current.generation))
        assertEquals(next, tracker.pending)
        assertTrue(tracker.fail(next.bookId, next.generation))
        assertNull(tracker.pending)
    }
    @Test fun errorAndEndClearStartupAndOrdinaryRebufferingUsesMedia3Intent() {
        val tracker = PlaybackStartTracker()
        tracker.start("book")
        assertFalse(tracker.loading("book", false, true, Player.STATE_IDLE, true))
        assertTrue(tracker.loading("book", false, true, Player.STATE_BUFFERING, false))
        assertFalse(tracker.loading("book", false, false, Player.STATE_BUFFERING, false))
        tracker.start("book")
        assertFalse(tracker.loading("book", false, true, Player.STATE_ENDED, false))
    }
}
