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
    @Test fun movingBetweenListsPreservesOtherMembershipsAndRejectsStaleDrags(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.workshopqa"))
        val library = (context.applicationContext as AudiobookApp).library
        val dao = library.dao
        val key = UUID.randomUUID().toString()
        val saved = Book(title = "A Library Journey", author = "Author $key", sourceId = "audible.owned",
            sourceBookId = key, narrator = "One", addedAt = READ_STATUS_ADDED_AT, finished = true)
        val audio = Book(title = saved.title, author = saved.author, sourceId = "audiobookbay", sourceBookId = key,
            narrator = "One", tracks = listOf(AudioTrack("file:///fixture.m4b", "Recording")))
        val other = audio.copy(id = "other-$key", sourceBookId = "other-$key", narrator = "Two")
        val first = library.createList("First $key").id
        val second = library.createList("Second $key").id
        val third = library.createList("Third $key").id
        val books = listOf(saved, audio, other)
        suspend fun assertLists(vararg expected: String) {
            val memberships = dao.allListMemberships().filter { it.bookId in setOf(saved.id, audio.id) }
            assertEquals(expected.size * 2, memberships.size)
            for (book in listOf(saved, audio)) {
                assertEquals(expected.toSet(), memberships.filter { it.bookId == book.id }.map { it.listId }.toSet())
            }
            assertTrue(dao.allListMemberships().none { it.bookId == other.id })
        }
        suspend fun reject(from: String, to: String, id: String = audio.id) {
            val error = runCatching { library.moveBookBetweenLists(id, from, to) }.exceptionOrNull()
            assertTrue("Expected move to fail, got $error", error is IllegalStateException)
        }
        try {
            books.forEach { dao.save(it) }
            dao.persistProgress(PlaybackProgress(audio.id, 0, 777, 999))
            library.moveBookBetweenLists(audio.id, "default", first)
            assertLists(first)
            assertFalse(dao.book(saved.id)!!.isReadStatusOnly)
            // A legacy alias can have a membership missing from the playable row.
            dao.addListMembership(LibraryListMembership(second, saved.id))
            library.moveBookBetweenLists(audio.id, first, third)
            assertLists(second, third)
            reject(first, second)
            reject("default", first)
            reject(third, "default")
            library.deleteList(first)
            reject(third, first)
            reject("default", third, "missing-$key")
            assertLists(second, third)
            library.moveBookBetweenLists(saved.id, second, third)
            assertLists(third)
            library.moveBookBetweenLists(audio.id, third, "default")
            assertLists()
            assertEquals(777L, dao.book(audio.id)!!.positionMs)
            assertEquals(audio.tracks, dao.book(audio.id)!!.tracks)
        } finally {
            books.forEach { dao.removeBook(it) }
            listOf(first, second, third).forEach { library.deleteList(it) }
        }
    }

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

    @Test fun suggestedListSavesAdditivelyInOneTransactionAndRejectsStaleOrEmptySelections(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "app.mybooks.redesignqa")
        val app = context.applicationContext as AudiobookApp
        val dao = app.library.dao
        val key = UUID.randomUUID().toString()
        val saved = Book(id = "saved-$key", title = "Dune", author = "Frank Herbert", sourceId = "audible", sourceBookId = "asin-$key")
        val downloaded = saved.copy(id = "downloaded-$key", sourceId = "audiobookbay", sourceBookId = "release-$key", acquisitionUri = "magnet:fixture")
        val other = Book(id = "other-$key", title = "Other", author = "Someone")
        val owned = mutableListOf(saved, downloaded, other)
        val existing = app.library.createList("Existing $key")
        val created = mutableListOf<LibraryList>()
        val repo = DiscoveryRepository(dao, { CatalogSearchBatch(emptyList(), emptyMap(), 0) }, { emptyList() }, canRemoveRatingRecord = { true })
        try {
            listOf(saved, downloaded, other).forEach { dao.save(it) }
            app.library.setBookLists(other.id, setOf(existing.id))
            try { app.library.createSuggestedList("Cozy picks $key", setOf(other.id, "missing-$key")); fail("Expected a removed-book failure") }
            catch (_: IllegalStateException) { }
            try { app.library.createSuggestedList("   ", setOf(other.id)); fail("Expected a name failure") } catch (_: IllegalArgumentException) { }
            try { app.library.createSuggestedList("Empty picks $key", emptySet()); fail("Expected an empty-selection failure") } catch (_: IllegalArgumentException) { }
            assertTrue(dao.allLists().none { it.name == "Cozy picks $key" || it.name == "Empty picks $key" })
            assertEquals(listOf(LibraryListMembership(existing.id, other.id)), dao.allListMemberships().filter { it.bookId == other.id })

            val list = app.library.createSuggestedList("  Cozy picks $key  ", setOf(saved.id, other.id))
            created += list
            assertEquals("Cozy picks $key", list.name)
            val memberships = dao.allListMemberships()
            assertEquals(setOf(saved.id, downloaded.id, other.id), memberships.filter { it.listId == list.id }.map { it.bookId }.toSet())
            assertEquals(setOf(existing.id, list.id), memberships.filter { it.bookId == other.id }.map { it.listId }.toSet())
            assertTrue(memberships.contains(LibraryListMembership(existing.id, other.id)))

            val candidate = CatalogBook("list-fixture", "$key-undo", "Fixture $key undo", "Fixture author")
            val undo = repo.rateFinished(candidate, "liked")
            val rated = dao.allBooks().single { it.sourceId == candidate.sourceId && it.sourceBookId == candidate.id }
            owned += rated
            assertTrue(rated.isReadStatusOnly)
            val ratedList = app.library.createSuggestedList("Rated picks $key", setOf(rated.id))
            created += ratedList
            assertFalse(dao.book(rated.id)!!.isReadStatusOnly)
            repo.undoFinishedRating(undo)
            assertNotNull(dao.book(rated.id))
            assertFalse(dao.book(rated.id)!!.isReadStatusOnly)
            assertTrue(dao.allListMemberships().contains(LibraryListMembership(ratedList.id, rated.id)))
        } finally {
            created.forEach { app.library.deleteList(it.id) }
            owned.forEach { dao.removeBook(it) }
            app.library.deleteList(existing.id)
        }
    }
}
