package app.mybooks.data

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.PublicShelfBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicShelfImportTest {
    private fun shelf(id: String, title: String, shelves: Set<String> = setOf("to-read"),
        sourceId: String = "goodreads") = PublicShelfBook(
        CatalogBook(sourceId, id, title, "Ada Reader", description = "Summary", coverUrl = "https://example.org/cover.jpg",
            durationMs = 123_000, sizeBytes = 456, narrator = "Edition narrator"), shelves, userRating = 4,
    )

    @Test fun `import skips source duplicates and exact cross source works without changing existing books`() {
        val existing = Book(id = "owned", title = "The Example", author = "Ada Reader", sourceId = "audible",
            sourceBookId = "audible-1", tracks = listOf(AudioTrack("file:///owned.m4b", "Owned")),
            trackIndex = 0, positionMs = 42_000, finished = false, description = "My own notes")
        val plan = planPublicShelfImport(listOf(existing), listOf(
            shelf("gr-1", "The Example", setOf("read")),
            shelf("gr-2", "New Story", setOf("read")),
            shelf("gr-2", "New Story", setOf("read")),
            shelf("gr-3", "New Story", setOf("to-read"), sourceId = "another-source"),
        ))

        assertEquals(1, plan.additions.size)
        assertEquals(3, plan.alreadyPresent)
        assertFalse(existing.finished)
        assertEquals("My own notes", existing.description)
        assertEquals(42_000L, existing.positionMs)
        assertEquals("file:///owned.m4b", existing.tracks.single().uri)
        val added = plan.additions.single()
        assertEquals("gr-2", added.sourceBookId)
        assertEquals("goodreads", added.sourceId)
        assertTrue(added.finished)
        assertTrue(added.tracks.isEmpty())
        assertEquals(0L, added.durationMs)
        assertEquals(0L, added.sizeBytes)
        assertEquals(null, added.narrator)
        assertEquals(null, added.acquisitionUri)
    }

    @Test fun `to read entries stay unfinished and repeat imports add nothing`() {
        val first = planPublicShelfImport(emptyList(), listOf(shelf("gr-1", "Unfinished")))
        assertEquals(1, first.additions.size)
        assertFalse(first.additions.single().finished)
        val repeat = planPublicShelfImport(first.additions, listOf(shelf("gr-1", "Unfinished")))
        assertTrue(repeat.additions.isEmpty())
        assertEquals(1, repeat.alreadyPresent)
    }

    @Test fun `source book identity protects existing title and finished state when remote metadata changes`() {
        val owned = Book(id = "local", title = "Preferred title", author = "Ada Reader",
            sourceId = "goodreads", sourceBookId = "gr-1", finished = false)
        val plan = planPublicShelfImport(listOf(owned), listOf(shelf("gr-1", "Retitled edition", setOf("read"))))
        assertTrue(plan.additions.isEmpty())
        assertEquals(1, plan.alreadyPresent)
        assertEquals("Preferred title", owned.title)
        assertFalse(owned.finished)
    }
}
