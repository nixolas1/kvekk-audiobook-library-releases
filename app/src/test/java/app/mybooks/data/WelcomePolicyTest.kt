package app.mybooks.data

import org.junit.Assert.*
import org.junit.Test

class WelcomePolicyTest {
    @Test fun freshInstallIsPending() { assertEquals("pending", initialWelcomeDisposition(false, 100, 100)) }
    @Test fun upgradedEmptyInstallIsNotForcedIntoSetup() { assertEquals("existing_install", initialWelcomeDisposition(false, 100, 200)) }
    @Test fun existingDataWinsEvenWhenInstallTimesMatch() { assertEquals("existing_install", initialWelcomeDisposition(true, 100, 100)) }
    @Test fun dismissedOrCompletedSetupIsNotPending() {
        listOf("skipped", "complete", "existing_install").forEach { assertFalse(WelcomeState(it, 2).pending) }
        assertTrue(WelcomeState("pending", 3).pending)
    }
    @Test fun removedSettingsAndOldReadyMapToFourPageReady() {
        assertEquals(0, fourPageWelcomeStep(0))
        assertEquals(1, fourPageWelcomeStep(1))
        assertEquals(2, fourPageWelcomeStep(2))
        assertEquals(3, fourPageWelcomeStep(3))
        assertEquals(3, fourPageWelcomeStep(4))
        assertEquals(0, fourPageWelcomeStep(-1))
        assertEquals(3, fourPageWelcomeStep(99))
    }

}
