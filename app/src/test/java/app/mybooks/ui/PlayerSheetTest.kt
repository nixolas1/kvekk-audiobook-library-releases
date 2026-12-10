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
    @Test fun artworkFillsEarlyAndMetadataWaitsUntilSheetIsNearlyOpen() {
        assertEquals(0f, playerArtworkExpansion(0f), 0f)
        assertEquals(1f, playerArtworkExpansion(1f), 0f)
        assertTrue(playerArtworkExpansion(.5f) > .8f)
        assertEquals(0f, playerExpandedContentAlpha(.75f), 0f)
        assertEquals(1f, playerExpandedContentAlpha(1f), .0001f)
        assertEquals(1f, playerCompactContentAlpha(0f), 0f)
        assertEquals(0f, playerCompactContentAlpha(.12f), 0f)
        // Compact metadata disappears before expanding artwork crosses its title inset.
        assertEquals(0f, playerCompactContentAlpha(.02f, 300f, 12f), 0f)
        assertTrue(playerCompactContentAlpha(.001f, 300f, 12f) > 0f)
    }

    @Test fun dragFollowsFingerClampsAtEndpointsAndCanReverse() {
        val state = PlayerSheetState().apply { travel = 800f }
        assertEquals(-200f, state.dragBy(-200f), .001f)
        assertEquals(.25f, state.expansion.floatValue, .001f)
        assertEquals(-600f, state.dragBy(-1000f), .001f)
        assertEquals(1f, state.expansion.floatValue, 0f)
        assertEquals(160f, state.dragBy(160f), .001f)
        assertEquals(.8f, state.expansion.floatValue, .001f)
        assertEquals(640f, state.dragBy(1000f), .001f)
        assertEquals(0f, state.expansion.floatValue, 0f)
    }

}
