package app.mybooks.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistorySeekCommandsTest {
    private val current = HistoryPosition(0, 500)
    private fun resolve(request: HistorySeekRequest, position: HistoryPosition = current, duration: Long = 2000) =
        request.resolve("book", listOf("book", "book"), position) { duration }

    @Test fun skipsUseServicePositionAndClampToFileBounds() {
        assertEquals(HistoryPosition(0, 1500), resolve(HistorySeekRequest("book", HistorySeekAction.SKIP_FORWARD, deltaMs = 1000)))
        assertEquals(HistoryPosition(0, 2000), resolve(HistorySeekRequest("book", HistorySeekAction.SKIP_FORWARD, deltaMs = 9000)))
        assertEquals(HistoryPosition(0, 0), resolve(HistorySeekRequest("book", HistorySeekAction.SKIP_BACK, deltaMs = -9000)))
        assertEquals(HistoryPosition(0, 9500), resolve(HistorySeekRequest("book", HistorySeekAction.SKIP_FORWARD, deltaMs = 9000), duration = -1))
        assertEquals(HistoryPosition(0, Long.MAX_VALUE), resolve(
            HistorySeekRequest("book", HistorySeekAction.SKIP_FORWARD, deltaMs = Long.MAX_VALUE), duration = 0))
    }

    @Test fun rewindCarriesRemainingTimeAcrossTracksAndStopsAtBookStart() {
        val request = HistorySeekRequest("book", HistorySeekAction.SKIP_BACK, deltaMs = -15000)
        val books = listOf("book", "book", "book")
        assertEquals(HistoryPosition(1, 47000), request.resolve("book", books, HistoryPosition(2, 2000)) { 60000 })
        assertEquals(HistoryPosition(0, 47000), request.copy(deltaMs = -75000).resolve("book", books, HistoryPosition(2, 2000)) { 60000 })
        assertEquals(HistoryPosition(0, 0), request.copy(deltaMs = -200000).resolve("book", books, HistoryPosition(2, 2000)) { 60000 })
        assertEquals(HistoryPosition(1, 0), request.resolve("book", books, HistoryPosition(1, 15000)) { 60000 })
        assertEquals(HistoryPosition(0, 45000), request.resolve("book", books, HistoryPosition(1, 0)) { 60000 })
    }

    @Test fun rewindDoesNotGuessUnknownDurationsOrCrossIntoAnotherBook() {
        val request = HistorySeekRequest("book", HistorySeekAction.SKIP_BACK, deltaMs = -15000)
        assertEquals(HistoryPosition(1, 0), request.resolve("book", listOf("other", "book"), HistoryPosition(1, 2000)) { 60000 })
        assertEquals(HistoryPosition(1, 0), request.resolve("book", listOf("book", "book"), HistoryPosition(1, 2000)) { -1 })
        assertEquals(HistoryPosition(1, 0), request.copy(deltaMs = Long.MIN_VALUE).resolve("book", listOf("other", "book"), HistoryPosition(1, 2000)) { 60000 })
    }

    @Test fun absoluteDestinationsKeepTrackAndRejectInvalidTargets() {
        for (action in listOf(HistorySeekAction.CHAPTER_SELECTED, HistorySeekAction.HISTORY_RESTORED)) {
            assertEquals(HistoryPosition(1, 1200), resolve(HistorySeekRequest("book", action, 1, 1200)))
            assertNull(resolve(HistorySeekRequest("book", action, 2, 1200)))
            assertNull(resolve(HistorySeekRequest("book", action, -1, 1200)))
            assertNull(resolve(HistorySeekRequest("book", action, 1, -1)))
        }
    }

    @Test fun staleBookOrMixedPlaylistCannotReceiveNamedSeek() {
        val request = HistorySeekRequest("book", HistorySeekAction.HISTORY_RESTORED, 1, 500)
        assertNull(request.resolve("other", listOf("other", "other"), current) { 2000 })
        assertNull(request.resolve("book", listOf("book", "other"), current) { 2000 })
        assertNull(resolve(request, HistoryPosition(3, 500)))
        assertNull(resolve(request.copy(bookId = "")))
    }

    @Test fun skipIntentRequiresMatchingDirection() {
        assertNull(resolve(HistorySeekRequest("book", HistorySeekAction.SKIP_BACK, deltaMs = 1)))
        assertNull(resolve(HistorySeekRequest("book", HistorySeekAction.SKIP_FORWARD, deltaMs = -1)))
        assertNull(resolve(HistorySeekRequest("book", HistorySeekAction.SKIP_FORWARD, deltaMs = 0)))
        // Clamping to the current point is observable to the service, which does not arm a marker.
        assertEquals(HistoryPosition(0, 0), resolve(
            HistorySeekRequest("book", HistorySeekAction.SKIP_BACK, deltaMs = -500), HistoryPosition(0, 0)))
    }

    @Test fun pendingLabelMatchesOnlyItsBookTrackAndMaskedDestination() {
        val pending = PendingHistorySeek(HistorySeekRequest("book", HistorySeekAction.CHAPTER_SELECTED, 1, 2000), HistoryPosition(1, 2000))
        assertTrue(pending.matches("book", "book", 1, 2000))
        assertTrue(pending.matches("book", "book", 1, 1999))
        assertFalse(pending.matches("book", "book", 1, 1998))
        assertFalse(pending.matches("book", "book", 1, 2001))
        assertFalse(pending.matches("book", "book", 0, 2000))
        assertFalse(pending.matches("other", "book", 1, 2000))
        assertFalse(pending.matches("book", "other", 1, 2000))
    }
}
