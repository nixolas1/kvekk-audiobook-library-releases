package app.mybooks.data

import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.PublicShelfBook
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Persistence transitions in the isolated QA package; no provider traffic or user data reset. */
class ReadStatusMembershipTest {
    @Test fun clearingFinishedPreservesSavedPlaybackAcrossRepositoryReads() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa"))
        val library = app.library
        val tracks = listOf(AudioTrack("file:///unfinished-fixture.m4b", "Sample audio", 180_000))
        val book = Book(title = "Sample finished status", tracks = tracks, finished = true,
            trackIndex = 0, positionMs = 90_000, lastPlayedAt = 123_456)
        try {
            library.dao.save(book)
            library.dao.persistProgress(PlaybackProgress(book.id, 0, 120_000, 234_567))
            library.setFinished(book.id, false)
            val persisted = library.dao.book(book.id)!!
            assertFalse(persisted.finished)
            assertEquals(tracks, persisted.tracks)
            assertEquals(120_000L, persisted.positionMs)
            assertEquals(234_567L, persisted.lastPlayedAt)
            assertEquals(PlaybackProgress(book.id, 0, 120_000, 234_567), library.dao.savedProgress(book.id))
            library.setFinished(book.id, false)
            assertEquals(persisted, library.dao.allBooks().single { it.id == book.id })
        } finally {
            library.dao.book(book.id)?.let { library.dao.removeBook(it) }
        }
    }

    @Test fun savesImportsDownloadsAndUndoPreserveExplicitMembership() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa"))
        val library = app.library
        val source = "read-membership-fixture"
        val baseline = library.dao.allBooks().map { it.id }.toSet()
        fun candidate(id: String) = CatalogBook(source, id, "Sample read membership $id", "Sample author")
        try {
            val savedUndo = library.setBookReadWithUndo(candidate("save"), true)
            val status = savedUndo.added.single()
            assertTrue(library.dao.book(status.id)!!.isReadStatusOnly)
            library.markBookRead(candidate("save"))
            assertTrue(library.dao.book(status.id)!!.isReadStatusOnly)
            assertEquals(status.id, library.add(Book(title = status.title, author = status.author, sourceId = source, sourceBookId = "save")))
            val saved = library.dao.book(status.id)!!
            assertFalse(saved.isReadStatusOnly)
            library.undoSeriesRead(savedUndo)
            assertNotNull(library.dao.book(status.id))
            assertEquals(saved.addedAt, library.dao.book(status.id)!!.addedAt)

            val importedUndo = library.setBookReadWithUndo(candidate("import"), true)
            library.importPublicShelf(listOf(PublicShelfBook(candidate("import"), setOf("read"))))
            val imported = library.dao.book(importedUndo.added.single().id)!!
            assertFalse(imported.isReadStatusOnly)
            library.undoSeriesRead(importedUndo)
            assertNotNull(library.dao.book(imported.id))

            val downloadedUndo = library.setBookReadWithUndo(candidate("download"), true)
            val downloadId = downloadedUndo.added.single().id
            val tracks = listOf(AudioTrack("file:///read-membership-fixture.m4b", "Sample audio", 60_000, sizeBytes = 100))
            library.acceptDownload("read-membership-job", "Sample", "https://example.test/sample", "HTTP", tracks,
                targetBookId = downloadId)
            library.undoSeriesRead(downloadedUndo)
            val downloaded = library.dao.book(downloadId)!!
            assertFalse(downloaded.isReadStatusOnly)
            assertEquals(tracks, downloaded.tracks)

            val unread = candidate("unread")
            val readUndo = library.setBookReadWithUndo(unread, true)
            val unreadUndo = library.setBookReadWithUndo(unread, false)
            assertNull(library.dao.book(readUndo.added.single().id))
            library.undoSeriesRead(unreadUndo)
            assertTrue(library.dao.book(readUndo.added.single().id)!!.finished)
            library.setFinished(readUndo.added.single().id, false)
            assertFalse(library.dao.book(readUndo.added.single().id)!!.isReadStatusOnly)
        } finally {
            library.dao.allBooks().filter { it.id !in baseline && it.sourceId == source }.forEach { library.dao.removeBook(it) }
        }
    }
}
