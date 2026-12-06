package app.mybooks

import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.*
import app.mybooks.sources.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class PublicShelfImportPersistenceTest {
    @Test fun importAndRepeatPreserveStoredAudioProgressAndCompletion(): Unit = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val library = app.library
        val beforeIds = library.dao.allBooks().map { it.id }.toSet()
        val owned = Book(id = "public-import-owned", title = "Public import owned fixture", author = "Fixture Writer",
            sourceId = "audible", sourceBookId = "owned-fixture", tracks = listOf(AudioTrack("file:///owned-fixture.m4b", "Fixture")), finished = false)
        try {
            library.dao.save(owned)
            library.dao.persistPlayback(owned.id, 0, 75_000, 1234)
            val incoming = listOf(
                PublicShelfBook(CatalogBook("goodreads", "fixture-owned", owned.title, owned.author), setOf("read")),
                PublicShelfBook(CatalogBook("goodreads", "fixture-new", "Public import new fixture", "Fixture Writer", description = "Full summary"), setOf("read")),
            )
            assertEquals(PublicShelfImportSummary(1, 1), library.importPublicShelf(incoming))
            assertEquals(PublicShelfImportSummary(0, 2), library.importPublicShelf(incoming))
            val preserved = library.dao.book(owned.id)!!
            assertEquals(75_000L, preserved.positionMs)
            assertEquals(owned.tracks, preserved.tracks)
            assertEquals("audible", preserved.sourceId)
            assertFalse(preserved.finished)
            val imported = library.dao.allBooks().single { it.sourceBookId == "fixture-new" }
            assertTrue(imported.finished)
            assertTrue(imported.tracks.isEmpty())
            assertEquals("Full summary", imported.description)
        } finally {
            library.dao.allBooks().filter { it.id !in beforeIds }.forEach { library.dao.removeBook(it) }
        }
    }
}
