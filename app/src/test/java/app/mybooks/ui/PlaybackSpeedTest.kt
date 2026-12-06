package app.mybooks.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackSpeedTest {
    @Test fun sliderSnapsToFiveHundredths() {
        assertEquals(.85f, quantizedSpeed(.85f), .0001f)
        assertEquals(1.35f, quantizedSpeed(1.374f), .0001f)
        assertEquals(1.4f, quantizedSpeed(1.38f), .0001f)
    }
    @Test fun openingPreservesSlowShortcutAndExistingCustomSpeed() {
        assertEquals(.85f, boundedSpeed(.85f), 0f)
        assertEquals(1.37f, boundedSpeed(1.37f), 0f)
    }
    @Test fun buttonsAddFiveHundredthsAndClampAtBounds() {
        assertEquals(.8f, adjustedSpeed(.85f, -.05f), .0001f)
        assertEquals(.9f, adjustedSpeed(.85f, .05f), .0001f)
        assertEquals(1.42f, adjustedSpeed(1.37f, .05f), .0001f)
        assertEquals(.5f, adjustedSpeed(.52f, -.05f), .0001f)
        assertEquals(2f, adjustedSpeed(1.98f, .05f), .0001f)
    }
    @Test fun boundsAndInvalidValuesAreSafe() {
        assertEquals(2f, quantizedSpeed(3f), 0f)
        assertEquals(.5f, quantizedSpeed(-1f), 0f)
        assertEquals(1f, quantizedSpeed(Float.NaN), 0f)
    }
}
