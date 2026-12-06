package app.mybooks.downloads.audible

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class NativeOfflineCleanupTest {
    @Test fun removingSameGrantTwiceDoesNotRequireUnrelatedLicenseEnumeration() {
        var exists = true
        var removals = 0
        val state = { if (exists) 1 else 0 }
        val remove = { exists = false; removals++; Unit }
        removeOfflineGrant(state, remove)
        removeOfflineGrant(state, remove)
        assertFalse(exists)
        assertEquals(1, removals)
    }

    @Test fun invalidAndConcurrentlyRemovedHandlesAreAlreadyGone() {
        var removals = 0
        removeOfflineGrant({ throw IllegalArgumentException() }, { removals++ })
        removeOfflineGrant({ 1 }, { throw IllegalArgumentException() })
        assertEquals(0, removals)
    }

    @Test fun platformFailureIsPropagatedSoCallerKeepsItsRecoveryRecord() {
        assertThrows(IOException::class.java) { removeOfflineGrant({ throw IOException() }, { fail("No deletion after query failed") }) }
        assertThrows(IOException::class.java) { removeOfflineGrant({ 1 }, { throw IOException() }) }
    }
}
