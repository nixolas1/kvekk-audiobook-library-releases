package app.mybooks.data

import app.mybooks.sources.CatalogBook
import org.junit.Assert.*
import org.junit.Test

class InterestedRepositoryTest {
    @Test fun interestIsAnIndependentWorkShortlistAndNeverRetainsAudioUrls() {
        val original = CatalogBook("catalog", "one", "The Book", "Writer", audioUrl = "https://private.example/audio")
        val first = toggleInterested(emptyList(), original)
        assertEquals(1, first.size)
        assertNull(first.single().audioUrl)
        assertEquals(original.title, first.single().title)
        assertTrue(toggleInterested(first, original.copy(sourceId = "other", id = "two")).isEmpty())
    }
    @Test fun addingInterestKeepsEarlierBooksAndUnknownAuthorsStaySeparate() {
        val first = CatalogBook("catalog", "one", "Book", "Unknown author")
        val second = first.copy(id = "two")
        assertEquals(listOf(second, first), toggleInterested(listOf(first), second))
        assertEquals(listOf(second), toggleInterested(listOf(second, first), first))
    }
}
