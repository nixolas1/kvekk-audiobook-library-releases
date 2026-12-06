package app.mybooks.ui

import app.mybooks.sources.CatalogBook
import org.junit.Assert.*
import org.junit.Test

class CoverWallTest {
    @Test fun providerOrderAndRecordingFactsArePreservedWhileConfidentWorksCollapse() {
        val first = CatalogBook("goodreads", "first", "The Book", "Writer", narrator = "Original", durationMs = 123)
        val second = CatalogBook("goodreads", "second", "Other Book", "Writer")
        val duplicate = first.copy(sourceId = "another", id = "recording", narrator = "Other", durationMs = 999)
        assertEquals(listOf(first, second), orderedRelatedWorks(listOf(first, second, duplicate)))
    }
    @Test fun unknownAuthorsAndDifferentVolumesRemainSeparate() {
        val first = CatalogBook("goodreads", "first", "Book", "Unknown author")
        val second = first.copy(id = "second")
        val volume = first.copy(id = "volume", title = "Book 2")
        assertEquals(listOf(first, second, volume), orderedRelatedWorks(listOf(first, second, volume)))
        assertTrue(orderedRelatedWorks(emptyList()).isEmpty())
    }
}
