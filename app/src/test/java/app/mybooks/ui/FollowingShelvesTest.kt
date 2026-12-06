package app.mybooks.ui

import app.mybooks.data.DiscoveryResult
import app.mybooks.sources.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

class FollowingShelvesTest {
    private val today = LocalDate.of(2026, 11, 9)
    private val alice = DiscoveryTarget("author", "Alice")
    private val zelda = DiscoveryTarget("author", "Zelda")
    private fun book(id: String, author: String, date: String?, source: String = "audible") = CatalogBook(source, id, id, author, releaseDate = date)

    @Test fun releasedDatesSortAuthorsAndCoversWithoutFutureOrMetadataElevation() {
        val results = mapOf(alice.key to DiscoveryResult(listOf(book("old", "Alice", "2025-01-01"),
            book("far preorder", "Alice", "2027-11-01"), book("bibliographic", "Alice", "2026-11-09", "goodreads"))),
            zelda.key to DiscoveryResult(listOf(book("recent", "Zelda", "2026-11-01"), book("unknown", "Zelda", null))))
        val sorted = followingAuthors(listOf(alice, zelda), results, FollowingSort.Recent, today)
        assertEquals(listOf("Zelda", "Alice"), sorted.map { it.target.name })
        assertEquals(listOf("old", "far preorder", "bibliographic"), sorted.last().recordings.map { it.book.title })
        assertEquals(listOf("recent", "unknown"), sorted.first().recordings.map { it.book.title })
        assertEquals(listOf("Alice", "Zelda"), followingAuthors(listOf(zelda, alice), results, FollowingSort.Alphabetical, today).map { it.target.name })
    }

    @Test fun authorShelfRejectsIrrelevantMatchesAndKeepsRecordingFactsOnChosenEdition() {
        val audio = book("Same work", "Alice", "2026-10-01").copy(narrator = "Actual narrator", durationMs = 100)
        val metadata = audio.copy(sourceId = "goodreads", releaseDate = "2026-11-01", narrator = "Metadata narrator", durationMs = 200)
        val results = mapOf(alice.key to DiscoveryResult(listOf(book("unrelated", "Alice Other", "2026-11-09"), metadata, audio)))
        val shelf = followingAuthors(listOf(alice), results, FollowingSort.Recent, today).single()
        assertEquals(1, shelf.recordings.size)
        assertEquals("audible", shelf.recordings.single().book.sourceId)
        assertEquals("2026-10-01", shelf.recordings.single().book.releaseDate)
        assertEquals("Actual narrator", shelf.recordings.single().book.narrator)
        assertEquals(100L, shelf.recordings.single().book.durationMs)
    }

    @Test fun undatedAndEmptyAuthorsRemainReachableAfterDatedAuthors() {
        val empty = DiscoveryTarget("author", "Empty")
        val narrator = DiscoveryTarget("narrator", "Voice")
        val sorted = followingAuthors(listOf(empty, alice, narrator, zelda), mapOf(
            alice.key to DiscoveryResult(listOf(book("month precision", "Alice", "2026-11"))),
            zelda.key to DiscoveryResult(listOf(book("released", "Zelda", "2020-01-01")))), FollowingSort.Recent, today)
        assertEquals(listOf("Zelda", "Alice", "Empty"), sorted.map { it.target.name })
        assertNull(recordingDay(sorted[1].recordings.single().book))
        assertTrue(sorted.last().recordings.isEmpty())
    }

    @Test fun catalogNoticeRequiresAFollowedAuthorWithBothBooksAndWarning() {
        val results = mapOf(alice.key to DiscoveryResult(listOf(book("known", "Alice", null)), warning = "Offline"),
            zelda.key to DiscoveryResult(emptyList(), warning = "Offline"))
        val authors = followingAuthors(listOf(alice, zelda), results, FollowingSort.Alphabetical, today)
        assertTrue(followingCatalogNotice(listOf(alice, zelda), authors, results))
        assertFalse(followingCatalogNotice(listOf(zelda), authors, results))
        assertFalse(followingCatalogNotice(listOf(alice), authors, results.mapValues { (_, result) -> result.copy(warning = null) }))
        assertFalse(followingCatalogNotice(emptyList(), authors, results))
        assertFalse(followingCatalogNotice(listOf(alice), emptyList(), results))
    }

    @Test fun independentCatalogLoadBoundsQueriesAndRetainsCachedBooksOnFailure() = runBlocking {
        val targets = (1..9).map { DiscoveryTarget("author", "Author $it") }
        val active = AtomicInteger(); val maximum = AtomicInteger()
        val updates = mutableMapOf<String, DiscoveryResult>()
        val settled = mutableSetOf<String>()
        var largestCacheBatch = 0
        loadFollowingCatalogs(targets, cached = { batch ->
            largestCacheBatch = maxOf(largestCacheBatch, batch.size)
            batch.associate { it.key to DiscoveryResult(listOf(book("cached", it.name, null))) }
        }, load = { target, _, _ ->
            val count = active.incrementAndGet(); maximum.updateAndGet { maxOf(it, count) }
            try { delay(5); if (target == targets.first()) error("Offline") else DiscoveryResult(listOf(book("fresh", target.name, "2026-11-01"))) }
            finally { active.decrementAndGet() }
        }) { key, result, complete -> updates[key] = result; if (complete) settled += key }
        assertEquals(2, maximum.get())
        assertEquals(2, largestCacheBatch)
        assertEquals(targets.map { it.key }.toSet(), settled)
        assertEquals("cached", updates[targets.first().key]!!.books.single().title)
        assertNotNull(updates[targets.first().key]!!.warning)
    }
}
