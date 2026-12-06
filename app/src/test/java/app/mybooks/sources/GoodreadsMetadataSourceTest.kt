package app.mybooks.sources

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GoodreadsMetadataSourceTest {
    private fun example(): String = listOf("examples/sources/goodreads.source.json", "../examples/sources/goodreads.source.json")
        .map(::File).first { it.isFile }.readText()
    private fun fixture(name: String) = checkNotNull(javaClass.classLoader.getResource("fixtures/plugins/$name")).readText()
    private fun source(fetcher: HttpFetcher = FakeFetcher { error("no request expected") }) =
        DeclarativeSource(SourcePackage.parse(example()), fetcher)

    @Test fun mapsRealAutocompleteFieldsAsBookMetadataOnly() {
        // Trimmed public response captured 2026-10-21; description.html is a provider-truncated excerpt.
        val books = source().map(fixture("goodreads-autocomplete.json"))
        val first = books.first()
        assertEquals("goodreads", first.sourceId)
        assertEquals("32758901", first.id)
        assertEquals("All Systems Red", first.title)
        assertEquals("Martha Wells", first.author)
        assertEquals(4.10, first.goodreadsRating!!, 0.001)
        assertEquals(415198, first.goodreadsRatingCount)
        assertEquals("https://www.goodreads.com/book/show/32758901", first.goodreadsUrl)
        assertTrue(first.description.startsWith("A murderous android"))
        assertFalse(first.description.contains("<i>"))
        assertTrue(first.coverUrl!!.startsWith("https://i.gr-assets.com/"))
        assertEquals(0L, first.durationMs)
        assertEquals(0L, first.sizeBytes)
        assertNull(first.narrator)
        assertNull(first.audioUrl)
        assertNull(first.audioKind)
    }

    @Test fun unrelatedStudyGuideDoesNotJoinOriginalWork() {
        val results = source().map(fixture("goodreads-autocomplete-specific.json"))
        assertEquals("SuperSummary", results[0].author)
        assertEquals("Martha Wells", results[1].author)
        val original = CatalogBook("audible", "B123", "Rogue Protocol", "Martha Wells")
        val grouped = groupCatalog(results + original)
        val matched = grouped.first { it.offers.any { b -> b.sourceId == "audible" } }
        assertEquals(setOf("audible", "goodreads"), matched.offers.map { it.sourceId }.toSet())
        assertEquals("35519101", matched.offers.first { it.sourceId == "goodreads" }.id)
        assertTrue(grouped.any { it.offers.singleOrNull()?.id == "254258085" })
    }

    @Test fun searchUsesVerifiedPublicAutocompleteEndpoint() = runBlocking {
        val fake = FakeFetcher { ok("[]") }
        val books = source(fake).search("All Systems Red")
        assertTrue(books.isEmpty())
        assertEquals("https://www.goodreads.com/book/auto_complete?format=json&q=All%20Systems%20Red", fake.requests.single())
    }

}
