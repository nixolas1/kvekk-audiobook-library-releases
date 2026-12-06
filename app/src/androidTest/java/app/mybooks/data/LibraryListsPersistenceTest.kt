package app.mybooks.data

import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.CatalogSearchBatch
import app.mybooks.AudiobookApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

class LibraryListsPersistenceTest {
    @Test fun explicitListAssignmentRetainsAndPromotesPastReadBooksAcrossRatingUndoOrRemoval(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "app.mybooks.redesignqa")
        val app = context.applicationContext as AudiobookApp
        val dao = app.library.dao
        val key = UUID.randomUUID().toString()
        val list = app.library.createList("Rating protection $key")
        val owned = mutableListOf<Book>()
        val repo = DiscoveryRepository(dao, { CatalogSearchBatch(emptyList(), emptyMap(), 0) }, { emptyList() }, canRemoveRatingRecord = { true })
        try {
            listOf("undo", "remove", "empty").forEach { action ->
                val candidate = CatalogBook("list-fixture", "$key-$action", "Fixture $key $action", "Fixture author")
                val undo = repo.rateFinished(candidate, "liked")
                val row = dao.allBooks().single { it.sourceId == candidate.sourceId && it.sourceBookId == candidate.id }
                owned += row
                assertTrue(row.isReadStatusOnly)
                app.library.setBookLists(row.id, if (action == "empty") emptySet() else setOf(list.id))
                if (action == "empty") assertTrue(dao.book(row.id)!!.isReadStatusOnly)
                else assertFalse(dao.book(row.id)!!.isReadStatusOnly)
                if (action == "remove") repo.rateFinished(candidate, null) else repo.undoFinishedRating(undo)
                if (action == "empty") assertNull(dao.book(row.id)) else {
                    assertNotNull(dao.book(row.id))
                    assertFalse(dao.book(row.id)!!.isReadStatusOnly)
                    assertTrue(dao.allListMemberships().contains(LibraryListMembership(list.id, row.id)))
                }
            }
        } finally {
            owned.forEach { dao.removeBook(it) }
            app.library.deleteList(list.id)
        }
    }

    @Test fun membershipsAreAtomicRestoreRemapsAndDeletingListKeepsProgress(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "app.mybooks.redesignqa")
        val app = context.applicationContext as AudiobookApp
        val key = UUID.randomUUID().toString()
        val book = Book(id = "book-$key", title = "Fixture", sourceId = "fixture", sourceBookId = key, positionMs = 321)
        val first = app.library.createList("First $key")
        val second = app.library.createList("Second $key")
        val restoredList = LibraryList("restore-$key", "Restored", 1)
        val settings = app.preferences.state.value
        try {
            app.preferences.update(settings.copy(folder = null))
            app.library.dao.save(book)
            app.library.dao.persistProgress(PlaybackProgress(book.id, 0, 777, 999))
            app.library.setBookLists(book.id, setOf(first.id, second.id))
            try { app.library.setBookLists(book.id, setOf(first.id, "missing-$key")); fail("Expected a removed-list failure") } catch (_: IllegalStateException) { }
            assertEquals(setOf(first.id, second.id), app.library.dao.allListMemberships().filter { it.bookId == book.id }.map { it.listId }.toSet())
            val incoming = book.copy(id = "incoming-$key", positionMs = 0)
            val backup = LibraryBackup(books = listOf(incoming), follows = emptyList(), feedback = emptyList(), lists = listOf(restoredList),
                listMemberships = listOf(LibraryListMembership(restoredList.id, incoming.id)))
            BackupRepository(app).restore(backup, false)
            app.library.renameList(restoredList.id, "Renamed locally")
            BackupRepository(app).restore(backup, false)
            assertEquals("Renamed locally", app.library.dao.allLists().single { it.id == restoredList.id }.name)
            assertTrue(app.library.dao.allListMemberships().contains(LibraryListMembership(restoredList.id, book.id)))
            app.library.deleteList(first.id)
            assertEquals(777L, app.library.dao.book(book.id)!!.positionMs)
            assertFalse(app.library.dao.allListMemberships().any { it.listId == first.id })
            app.library.dao.removeBook(book)
            assertFalse(app.library.dao.allListMemberships().any { it.bookId == book.id })
        } finally {
            app.preferences.update(settings)
            app.library.dao.removeBook(book)
            listOf(first.id, second.id, restoredList.id).forEach { app.library.deleteList(it) }
        }
    }
}
