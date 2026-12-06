package app.mybooks.sources

import org.junit.Assert.*
import org.junit.Test

class RecommendationOwnershipTest {
    private val owned = CatalogBook("audible", "owned", "The Player Who Reached the Top, Book 12", "Rick Scar", series = "The Player Who Reached the Top #12")
    @Test fun sameVolumeAcrossSourcesAndSubtitleVariantsIsOwned() {
        val ownership = RecommendationOwnership(listOf(owned))
        assertTrue(ownership.contains(owned.copy(sourceId = "goodreads", id = "other", title = "The Player Who Reached the Top, Book 12", series = "The Player Who Reached the Top #12")))
        assertTrue(ownership.contains(owned.copy(sourceId = "libby", title = "The Player Who Reached the Top, Book XII")))
    }
    @Test fun laterVolumesAndDifferentAuthorsRemainAvailable() {
        val ownership = RecommendationOwnership(listOf(owned))
        assertFalse(ownership.contains(owned.copy(id = "13", title = "The Player Who Reached the Top, Book 13", series = "The Player Who Reached the Top #13")))
        assertFalse(ownership.contains(owned.copy(id = "different-work", author = "Another Writer")))
    }
    @Test fun ownedProviderOfferIsExcludedBeforeLibraryImport() {
        assertTrue(RecommendationOwnership(emptyList()).contains(owned.copy(sourceId = "audible.owned")))
    }
    @Test fun romanRepeatedSubtitleAndContributorRolesReuseEstablishedMatching() {
        val saved = CatalogBook("audible", "12", "Player Reached the Top: LitRPG Series, Book XII", "Rick Scar, Dark Matter - translator")
        val offer = saved.copy(sourceId = "audiobookbay", id = "abb12", author = "Rick Scar",
            title = "Player Reached the Top: LitRPG Series, Book XII Player Reached the Top, Book 12")
        val ownership = RecommendationOwnership(listOf(saved))
        assertTrue(ownership.contains(offer))
        assertFalse(ownership.contains(offer.copy(title = offer.title.replace("Book 12", "Book 13"))))
    }
    @Test fun distinctColonTitlesNeverCollapseAndEditedOwnedRecordingStillMatches() {
        val saved = CatalogBook("audible", "one", "Star Wars: One", "Writer")
        val ownership = RecommendationOwnership(listOf(saved))
        assertFalse(ownership.contains(saved.copy(sourceId = "libby", id = "two", title = "Star Wars: Two")))
        assertTrue(ownership.contains(saved.copy(title = "An edited title")))
    }

}
