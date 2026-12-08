package app.mybooks.sources

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MetadataTextTest {
    @Test fun keepsCreditsTitlesAndSeparators() {
        assertEquals("Neil Gaiman & Terry Pratchett; Ursula K. Le Guin", MetadataText.line("  Neil Gaiman \t& Terry Pratchett;\nUrsula K. Le Guin  "))
        assertEquals("Saga: Book 2 (A Story)", MetadataText.line("Saga: Book 2 (A Story)"))
        assertEquals("René O'Connor", MetadataText.line("René O'Con\u0000nor"))
        assertEquals("A B", MetadataText.line("A\u00a0B"))
    }

    @Test fun boundsMetadataWithoutChangingRecordingFacts() {
        val original = CatalogBook("source", "id", "T".repeat(320), "A".repeat(320),
            series = "S".repeat(220), narrator = "N".repeat(320), tags = List(22) { "tag$it" + "x".repeat(70) },
            audioUrl = "https://example.org/book.m4b", durationMs = 1234, sizeBytes = 5678)
        val bounded = original.normalizedMetadata()
        assertEquals(300, bounded.title.length)
        assertEquals(300, bounded.author.length)
        assertEquals(200, bounded.series!!.length)
        assertEquals(300, bounded.narrator!!.length)
        assertEquals(20, bounded.tags.size)
        assertTrue(bounded.tags.all { it.length <= 60 })
        assertEquals(original.audioUrl, bounded.audioUrl)
        assertEquals(original.durationMs, bounded.durationMs)
        assertEquals(original.sizeBytes, bounded.sizeBytes)
        assertEquals(bounded, bounded.normalizedMetadata())
    }

    @Test fun truncationDoesNotSplitSurrogatePairs() {
        assertEquals("abc", MetadataText.line("abc😀d", 4))
        assertEquals("abc😀", MetadataText.line("abc😀d", 5))
    }

    @Test fun ordinaryMatchingRetainsCoauthorsAndVolumeDistinctions() {
        val a = CatalogBook("a", "one", "The Good Omens (Unabridged)", "Neil Gaiman & Terry Pratchett")
        val b = CatalogBook("b", "two", "Good Omens", "Terry Pratchett; Neil Gaiman")
        assertEquals(catalogWorkKey(a), catalogWorkKey(b))
        assertTrue(sameDetailWork(a, b))
        assertEquals("Good Omens", detailSearchTitle(b))
        assertEquals("Terry Pratchett", withoutAuthorSuffix("Terry Pratchett - Author"))
        assertEquals(setOf("terry", "pratchett", "neil", "gaiman"), creditWords(a.author))
    }

    @Test fun matchingUsesTheSameBoundedInputAsImport() {
        val credit = "Contributor ".repeat(32)
        val title = "Chapter ".repeat(45)
        val book = CatalogBook("a", "id", title, credit)
        assertEquals(catalogWorkKey(book.normalizedMetadata()), catalogWorkKey(book))
        assertEquals(detailSearchTitle(book.normalizedMetadata()), detailSearchTitle(book))
        assertEquals(creditWords(MetadataText.line(credit)), creditWords(credit))
        assertEquals(SearchRanking.stripAnnotations(MetadataText.line(title)), SearchRanking.stripAnnotations(title))
    }
}
