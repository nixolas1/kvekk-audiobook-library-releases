package app.mybooks.sources.downpour

import app.mybooks.data.Book
import app.mybooks.data.AudioTrack
import app.mybooks.sources.CatalogBook
import org.junit.Assert.fail
import org.junit.Test

class DownpourTargetEditionTest {
    private val edition = CatalogBook("downpour", "book-exact-edition", "Example", "Author")

    @Test fun downpourSavedBookKeepsItsExactEdition() {
        requireDownpourTargetEdition(Book(title = "Example", sourceId = "downpour", sourceBookId = edition.id), edition)
        try {
            requireDownpourTargetEdition(Book(title = "Example", sourceId = "downpour", sourceBookId = "book-other-edition"), edition)
            fail("Another Downpour edition must not attach")
        } catch (_: IllegalStateException) { }
    }

    @Test fun playableExistingBookCannotBeReplacedByAnotherProviderOffer() {
        val target = Book(title = "Example", sourceId = "org.openlibrary.metadata", sourceBookId = "OL-fixture",
            tracks = listOf(AudioTrack("content://fixture/audio", "existing.mp3")))
        try {
            requireDownpourTargetEdition(target, edition)
            fail("Existing playable audio must be preserved")
        } catch (_: IllegalStateException) { }
    }

    @Test fun selectedDownpourOfferMayTargetExistingBookFromAnotherSource() {
        requireDownpourTargetEdition(Book(title = "Example", sourceId = "org.openlibrary.metadata", sourceBookId = "OL-fixture"), edition)
        try {
            requireDownpourTargetEdition(Book(title = "Example"), edition.copy(sourceId = "other"))
            fail("Another provider cannot use Downpour acquisition")
        } catch (_: IllegalArgumentException) { }
    }
}
