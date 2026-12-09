package app.mybooks.updates

import org.junit.Assert.assertEquals
import org.junit.Test

class FocusedUpdatePromptTest {
    @Test fun focusedRequestLaunchesOnlyOnce() {
        var launches = 0
        val request = FocusedUpdatePrompt { true }.newRequest()
        repeat(2) { request.whenReady { launches++ } }
        assertEquals(1, launches)
    }

    @Test fun returningAfterBackgroundReadinessDoesNotLaunch() {
        var focused = false
        var launches = 0
        val request = FocusedUpdatePrompt { focused }.newRequest()
        request.whenReady { launches++ }
        focused = true
        request.whenReady { launches++ }
        assertEquals(0, launches)
    }

    @Test fun focusIsReadAtReadinessRatherThanAtTap() {
        var focused = true
        var launches = 0
        val request = FocusedUpdatePrompt { focused }.newRequest()
        focused = false
        request.whenReady { launches++ }
        assertEquals(0, launches)
    }

    @Test fun disposedInitiatingScreenCannotLaunchFromReplacementScreen() {
        var launches = 0
        val screen = FocusedUpdatePrompt { true }
        val request = screen.newRequest()
        screen.dispose()
        FocusedUpdatePrompt { true }.newRequest()
        request.whenReady { launches++ }
        assertEquals(0, launches)
    }

    @Test fun sameWindowPlayerOverlayAtReadinessConsumesAutomaticPrompt() {
        var uncovered = true
        var launches = 0
        val request = FocusedUpdatePrompt { uncovered }.newRequest()
        uncovered = false
        request.whenReady { launches++ }
        uncovered = true
        request.whenReady { launches++ }
        assertEquals(0, launches)
    }

    @Test fun laterExplicitUpdateCanCreateANewRequest() {
        var launches = 0
        val screen = FocusedUpdatePrompt { true }
        repeat(2) { screen.newRequest().whenReady { launches++ } }
        assertEquals(2, launches)
    }
}
