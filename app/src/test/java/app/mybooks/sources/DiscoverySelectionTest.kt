package app.mybooks.sources

import org.junit.Assert.*
import org.junit.Test

class DiscoverySelectionTest {
    @Test fun visibleEditPreservesHiddenExplicitSelectionsAndAppliesVisibleToggles() {
        val previous = setOf("community.private", "soulseek", "goodreads")
        val visible = setOf("goodreads", "org.archive.librivox")
        val updated = selectionAfterVisibleEdit(previous, setOf("org.archive.librivox"), visible)
        assertEquals(setOf("community.private", "soulseek", "org.archive.librivox"), updated)
        assertFalse(sourceEnabled(updated, "goodreads"))
        assertTrue(sourceEnabled(updated, "org.archive.librivox"))
        assertFalse(sourceEnabled(updated, "community.disabled"))
    }
    @Test fun visibleEditKeepsExplicitEmptyAndNullTransitionsPredictable() {
        val visible = setOf("goodreads", "org.archive.librivox")
        assertEquals(emptySet<String>(), selectionAfterVisibleEdit(emptySet(), emptySet(), visible))
        assertEquals(setOf("goodreads"), selectionAfterVisibleEdit(null, setOf("goodreads"), visible))
    }
    @Test fun legacyInstallKeepsAllInstalledSources() { assertTrue(sourceEnabled(null, "audible")); assertTrue(sourceEnabled(null, "community.new")) }
    @Test fun audiobookBayIsOffByDefaultButHonorsExplicitChoice() {
        assertFalse(sourceEnabled(null, "audiobookbay"))
        assertTrue(sourceEnabled(setOf("audiobookbay"), "audiobookbay"))
        assertTrue(sourceRequiresTerms("audiobookbay"))
        assertFalse(sourceRequiresTerms("audible"))
    }
    @Test fun explicitlyEmptySelectionDoesNotFallBackToAll() { assertFalse(sourceEnabled(emptySet(), "audible")); assertFalse(sourceEnabled(emptySet(), "audiobookdb")) }
    @Test fun explicitSelectionIncludesOnlyChosenSources() {
        val selected = setOf("org.archive.librivox", "goodreads")
        assertTrue(sourceEnabled(selected, "org.archive.librivox"))
        assertFalse(sourceEnabled(selected, "audible"))
        assertFalse(sourceEnabled(selected, "community.new"))
    }
    @Test fun bundledInstallJoinsExplicitSelectionButNotNullOrOptIn() {
        assertNull(selectionAfterBundledInstall(null, "org.archive.audiobooks"))
        assertEquals(setOf("a", "org.archive.audiobooks"), selectionAfterBundledInstall(setOf("a"), "org.archive.audiobooks"))
        assertEquals(setOf("a"), selectionAfterBundledInstall(setOf("a"), "audiobookbay"))
    }
}
