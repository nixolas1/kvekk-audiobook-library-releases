package app.mybooks.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExploreSearchSessionTest {
    @Test fun activeUseDoesNotExpireJustBecauseTheQueryIsOld() {
        val session = ExploreSearchSession()
        assertFalse(session.resume(0))
        assertFalse(session.resume(ExploreSearchSession.INACTIVITY_MS * 10))
    }

    @Test fun quickDetailsAndTabTripsKeepTheSearch() {
        val session = ExploreSearchSession()
        session.leave(100)
        assertFalse(session.resume(100 + ExploreSearchSession.INACTIVITY_MS - 1))
        // A new short trip starts its own inactivity interval.
        session.leave(2_000_000)
        assertFalse(session.resume(2_000_001))
    }

    @Test fun fifteenMinutesAwayExpiresOnce() {
        val session = ExploreSearchSession()
        session.leave(100)
        assertTrue(session.resume(100 + ExploreSearchSession.INACTIVITY_MS))
        assertFalse(session.resume(100 + ExploreSearchSession.INACTIVITY_MS + 1))
    }

    @Test fun stopThenDisposalDoesNotRestartTheAwayClock() {
        val session = ExploreSearchSession()
        session.leave(100)
        session.leave(100 + ExploreSearchSession.INACTIVITY_MS - 1)
        assertTrue(session.resume(100 + ExploreSearchSession.INACTIVITY_MS))
    }

    @Test fun restoredAbsenceAndRebootAreHandled() {
        assertTrue(ExploreSearchSession(100).resume(100 + ExploreSearchSession.INACTIVITY_MS))
        assertTrue(ExploreSearchSession(1_000_000).resume(10))
    }
}
