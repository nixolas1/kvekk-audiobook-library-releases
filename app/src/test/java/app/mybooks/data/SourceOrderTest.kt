package app.mybooks.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SourceOrderTest {
    @Test fun defaultsIncludeLibroAfterKobo() {
        assertEquals(listOf("audible", "kobo", "librofm", "org.archive.librivox", "community"),
            orderSources(listOf("community", "org.archive.librivox", "librofm", "kobo", "audible"), emptyList()) { it })
    }
    @Test fun defaultsPlaceHooplaAfterLibby() {
        assertEquals(listOf("audiobookshelf", "no.deichman.libby", "hoopla", "downpour", "community"),
            orderSources(listOf("community", "downpour", "hoopla", "no.deichman.libby", "audiobookshelf"), emptyList()) { it })
    }
    @Test fun canonicalizesOwnedAudibleAndLibraryAliasesWithoutDuplicates() {
        assertEquals(listOf("audible", "no.deichman.libby", "kobo"),
            normalizeSourceOrder(listOf("audible.library", "audible.owned", "audible", "libby.branch", "no.deichman.libby", "kobo", "", "bad id")))
    }
    @Test fun customOrderOverridesDefaultsAndKeepsNewSources() {
        assertEquals(listOf("librofm", "kobo", "audible.owned", "downpour", "community"),
            orderSources(listOf("downpour", "audible.owned", "kobo", "community", "librofm"), listOf("librofm", "kobo")) { it })
    }
    @Test fun movesVisibleNeighborsWhilePreservingRemovedSources() {
        val saved = listOf("kobo", "removed-source", "audible", "community")
        val moved = movedSourceOrder(listOf("kobo", "audible", "community"), saved, "audible", -1)
        assertEquals(listOf("audible", "removed-source", "kobo", "community"), moved.take(4))
        assertEquals(listOf("audible", "kobo", "community"), orderSources(listOf("kobo", "audible", "community"), moved) { it })
    }
    @Test fun boundaryMoveDoesNotChangeSavedOrder() {
        val saved = listOf("kobo", "audible")
        assertEquals(saved, movedSourceOrder(listOf("kobo", "audible"), saved, "kobo", -1))
    }
}
