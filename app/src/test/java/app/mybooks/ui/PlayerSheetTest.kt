package app.mybooks.ui

import org.junit.Assert.*
import org.junit.Test

class PlayerSheetTest {
    @Test fun downwardDistanceDismissesButSmallDragReturns() {
        assertFalse(shouldDismissPlayerSheet(120f, 1000f, 0f))
        assertTrue(shouldDismissPlayerSheet(230f, 1000f, 0f))
    }
    @Test fun intentionalFlingDismissesButTapJitterDoesNot() {
        assertTrue(shouldDismissPlayerSheet(60f, 1000f, 1500f))
        assertFalse(shouldDismissPlayerSheet(10f, 1000f, 1500f))
        assertFalse(shouldDismissPlayerSheet(60f, 1000f, -1500f))
    }
    @Test fun upwardExpansionRequiresIntentionalDistanceOrFling() {
        assertTrue(shouldExpandPlayerSheet(.23f, 0f))
        assertFalse(shouldExpandPlayerSheet(.1f, 0f))
        assertTrue(shouldExpandPlayerSheet(.1f, -1500f))
        assertFalse(shouldExpandPlayerSheet(.01f, -1500f))
        assertFalse(shouldExpandPlayerSheet(.1f, 1500f))
    }

}
