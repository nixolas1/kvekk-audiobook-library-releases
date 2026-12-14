package app.mybooks.ui

import org.junit.Assert.*
import org.junit.Test

class CompanionImagesTest {
    @Test fun sampleSizeComesFromRealDimensionsNotStoredOnes() {
        // A crafted EPUB stores a small header size while the decoder sees 400 M pixels.
        val sample = chooseSampleSize(20000, 20000, 2048)
        assertTrue(sample > 1)
        assertTrue(fitsDecodeBudget(20000 / sample, 20000 / sample))
    }

    @Test fun pixelBudgetDownsamplesBeyondWhatTheTargetNeeds() {
        assertEquals(1, chooseSampleSize(2048, 2048, 2048))
        assertEquals(2, chooseSampleSize(4000, 4000, 2048))
        assertEquals(1, chooseSampleSize(300, 200, 2048))
    }

    @Test fun budgetAppliesWithoutATargetAndToThumbnails() {
        assertEquals(8, chooseSampleSize(20000, 20000, 0))
        assertEquals(64, chooseSampleSize(20000, 20000, 256))
        assertTrue(fitsDecodeBudget(20000 / 64, 20000 / 64))
    }

    @Test fun budgetStaysWellUnderThePlatformDrawLimit() {
        assertTrue(MAX_DECODE_PIXELS * 4 < 64L * 1024 * 1024)
        assertFalse(fitsDecodeBudget(6000, 6000))
        assertTrue(fitsDecodeBudget(2500, 2500))
    }
}
