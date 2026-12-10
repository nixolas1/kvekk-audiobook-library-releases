package app.mybooks.sources

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CoverSearchTest {
    private val seed = CatalogBook("library", "private-id", "Pride and Prejudice", "Jane Austen", isbn = "9780141439518")
    private val art = seed.copy(sourceId = "org.openlibrary.metadata", id = "/works/OL66554W",
        coverUrl = "https://covers.openlibrary.org/b/id/12-S.jpg", isbn = null)

    @Test fun prefersLargeArtworkAndRejectsWrongWorkOrUnsafeImage() {
        val cover = requireNotNull(coverCandidate(seed, art, "Open Library"))
        assertEquals("https://covers.openlibrary.org/b/id/12-L.jpg?default=false", cover.image)
        assertEquals("https://openlibrary.org/works/OL66554W", cover.page)
        assertNull(coverCandidate(seed, art.copy(author = "Another Author"), "Source"))
        assertNull(coverCandidate(seed, art.copy(title = "Pride and Prejudice 2"), "Source"))
        for (uri in listOf("file:///private/file", "abs-cover://unexpected", "https://user:secret@example.com/")) {
            assertNull(coverCandidate(seed, art.copy(coverUrl = uri), "Source"))
        }
        assertTrue(requireNotNull(coverCandidate(seed, art.copy(title = "Alternate title", isbn = "0-14-143951-3"), "Source")).exactEdition)
    }

    @Test fun partialResultsSurviveFailureAndDuplicatesPreferExactEditionAndFullCover() = runBlocking {
        val cover = requireNotNull(coverCandidate(seed, art, "Catalog"))
        val full = cover.copy(image = "https://example.org/full")
        val search = CoverSearch(listOf(
            CoverSearchProvider("Offline") { error("No network") },
            CoverSearchProvider("Timed out") { throw CancellationException("Provider timeout") },
            CoverSearchProvider("Archive") { listOf(cover.copy(thumbnail = true), full.copy(thumbnail = true)) },
            CoverSearchProvider("Catalog") { listOf(cover.copy(exactEdition = true), full) },
        ))
        val states = mutableListOf<CoverSearchResult>()
        search.search(seed) { states.add(it) }
        assertEquals(setOf("Offline", "Timed out"), states.last().unavailable.toSet())
        assertEquals(listOf(cover.copy(exactEdition = true), full), states.last().candidates)
        assertFalse(states.last().searching)
        assertTrue(states.dropLast(1).all { it.searching })
    }

    @Test fun dismissCancelsProviders() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val search = CoverSearch(listOf(CoverSearchProvider("Catalog") {
            started.complete(Unit)
            try { awaitCancellation() } finally { stopped.complete(Unit) }
        }))
        val job = launch { search.search(seed) {} }
        started.await()
        job.cancelAndJoin()
        assertTrue(stopped.isCompleted)
    }

    @Test fun archiveUsesBibliographicTermsAndMatchesScalarOrListMetadata() = runBlocking {
        val archive = InternetArchiveCovers(HttpFetcher { url, hosts ->
            assertEquals(setOf("archive.org"), hosts)
            assertFalse(url.contains(seed.id))
            assertTrue(url.contains(seed.isbn!!))
            FetchResult(200, """{"response":{"docs":[
                {"identifier":"copy1","creator":"Austen, Jane, 1775-1817","title":"Pride and Prejudice"},
                {"identifier":"copy2","creator":["Jane Austen"],"title":"Alternate title","isbn":["0141439513"]},
                {"identifier":"wrong","creator":"Another author","title":"Pride and Prejudice"},
                {"identifier":"../bad","creator":"Jane Austen","title":"Pride and Prejudice"}
            ]}}""")
        })
        val result = archive.search(seed)
        assertEquals(listOf("https://archive.org/services/img/copy1", "https://archive.org/services/img/copy2"), result.map { it.image })
        assertEquals("Jane Austen", result.first().author)
        assertTrue(result.last().exactEdition)
        assertEquals("https://archive.org/details/copy2", result.last().page)
    }
}
