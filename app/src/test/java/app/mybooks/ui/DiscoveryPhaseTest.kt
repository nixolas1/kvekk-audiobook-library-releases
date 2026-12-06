package app.mybooks.ui

import org.junit.Assert.*
import org.junit.Test

class DiscoveryPhaseTest {
    private fun phase(ready: Boolean = true, targets: Int = 3, checks: Boolean = true, ranked: Boolean = true, shelves: Boolean = false) = discoveryPhase(ready, targets, checks, ranked, shelves)

    @Test fun targetsGapIsLoadingNotEmpty() = assertEquals(DiscoveryPhase.Loading, phase(ready = false, targets = 0))
    @Test fun unsettledChecksOrRankingStayLoading() {
        assertEquals(DiscoveryPhase.Loading, phase(checks = false))
        assertEquals(DiscoveryPhase.Loading, phase(ranked = false))
    }
    @Test fun emptyOnlyWhenSettled() {
        assertEquals(DiscoveryPhase.NoSuggestions, phase())
        assertEquals(DiscoveryPhase.NoTargets, phase(targets = 0))
    }
    @Test fun shelvesStayVisibleWhileRefreshing() = assertEquals(DiscoveryPhase.Ready, phase(checks = false, ranked = false, shelves = true))
    @Test fun statusLine() {
        assertEquals("Updated 14:32 · 12/12 checked", discoveryStatusLine(12, 12, "14:32"))
        assertEquals("3/3 checked", discoveryStatusLine(3, 3, null))
    }
}
