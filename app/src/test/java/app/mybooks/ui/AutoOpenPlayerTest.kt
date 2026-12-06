package app.mybooks.ui

import org.junit.Assert.*
import org.junit.Test

class AutoOpenPlayerTest {
    @Test fun opensOnceForARestoredBook() {
        assertTrue(shouldAutoOpenPlayer(false, "book", null, false))
        assertFalse(shouldAutoOpenPlayer(true, "book", null, false))
    }
    @Test fun notificationRouteWinsBeforeRestoredPlayerArrives() {
        assertFalse(shouldAutoOpenPlayer(false, "restored-book", null, false, "recording-key"))
        assertFalse(shouldAutoOpenPlayer(false, "restored-book", null, false, "agenda"))
        assertFalse(shouldAutoOpenPlayer(true, "restored-book", null, false, null))
    }
    @Test fun staysClosedWithoutARestoredBook() = assertFalse(shouldAutoOpenPlayer(false, null, null, false))
    @Test fun installLinkAndOtherScreensWin() {
        assertFalse(shouldAutoOpenPlayer(false, "book", "https://example.com/source.json", false))
        assertFalse(shouldAutoOpenPlayer(false, "book", null, true))
    }
}
