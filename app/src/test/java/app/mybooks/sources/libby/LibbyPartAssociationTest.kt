package app.mybooks.sources.libby

import org.junit.Assert.*
import org.junit.Test

class LibbyPartAssociationTest {
    @Test fun selectedUniqueDurationPasses() {
        assertTrue(libbyPartDurationIsUnique(1_304_320, 0, listOf(1_304_300, 1_582_100, 42_450)))
    }
    @Test fun prefetchedDifferentOrdinalDoesNotPassSelectedPart() {
        assertFalse(libbyPartDurationIsUnique(1_582_106, 0, listOf(1_304_300, 1_582_100, 42_450)))
    }
    @Test fun sameOrSimilarDurationIsAmbiguousEvenWithSelectedFocus() {
        assertFalse(libbyPartDurationIsUnique(1_304_320, 0, listOf(1_304_300, 1_304_300)))
        assertFalse(libbyPartDurationIsUnique(1_304_320, 0, listOf(1_304_300, 1_304_350)))
    }
    @Test fun preciseMp3ClockDistinguishesPartsInsideTheBroadWindow() {
        assertTrue(libbyPartDurationIsUnique(1_304_320, 0, listOf(1_304_320, 1_303_457)))
        assertFalse(libbyPartDurationIsUnique(1_303_457, 0, listOf(1_304_320, 1_303_457)))
    }
    @Test fun impreciseClockFallsBackOnlyWhenBroadMatchIsUnique() {
        assertTrue(libbyPartDurationIsUnique(1_304_600, 0, listOf(1_304_320, 1_582_100)))
        assertFalse(libbyPartDurationIsUnique(1_304_600, 0, listOf(1_304_320, 1_303_457)))
    }

    @Test fun equalDuration48PartChunksAreAllowedBySelectionMatcher() {
        val manifest = List(47) { 900_000L } + listOf(420_000L)
        assertTrue(libbyPartDurationMatchesSelection(900_012L, 0, manifest, exactPathMatched = false))
        assertTrue(libbyPartDurationMatchesSelection(900_012L, 24, manifest, exactPathMatched = false))
        assertTrue(libbyPartDurationMatchesSelection(420_005L, 47, manifest, exactPathMatched = false))
        assertFalse(libbyPartDurationMatchesSelection(420_005L, 0, manifest, exactPathMatched = false))
    }

    @Test fun exactPathMatchedEqualDurationPartIsAllowed() {
        val manifest = listOf(1_304_300L, 1_304_300L, 1_304_350L)
        assertTrue(libbyPartDurationMatchesSelection(1_304_320L, 0, manifest, exactPathMatched = true))
        assertTrue(libbyPartDurationMatchesSelection(1_304_320L, 1, manifest, exactPathMatched = true))
        assertFalse(libbyPartDurationMatchesSelection(1_582_100L, 0, manifest, exactPathMatched = true))
    }

    @Test fun uniqueDurationManifestStillRejectsPrefetchedNeighbor() {
        val manifest = listOf(1_304_300L, 1_582_100L, 42_450L)
        assertTrue(libbyPartDurationMatchesSelection(1_304_320L, 0, manifest, exactPathMatched = false))
        assertFalse(libbyPartDurationMatchesSelection(1_582_106L, 0, manifest, exactPathMatched = false))
        assertFalse(libbyPartDurationMatchesSelection(42_450L, 1, manifest, exactPathMatched = false))
    }
}
