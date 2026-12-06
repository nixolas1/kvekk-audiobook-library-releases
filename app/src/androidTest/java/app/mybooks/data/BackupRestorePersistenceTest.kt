package app.mybooks.data

import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class BackupRestorePersistenceTest {
    @Test fun repeatedRestoreRepairsOnlyMissingSeriesAndKeepsCurrentLibraryData(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "app.mybooks.redesignqa")
        val app = context.applicationContext as AudiobookApp
        val id = "series-restore-${UUID.randomUUID()}"
        val originalSettings = app.preferences.state.value
        val audio = File(context.cacheDir, "$id.wav").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val book = Book(id = id, title = "Current title", author = "Current author", finished = true,
            tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), "Original", managed = false)),
            positionMs = 321, lastPlayedAt = 999)
        val mark = Bookmark(id = "mark-$id", bookId = id, title = "Current bookmark", trackIndex = 0, positionMs = 123)
        try {
            app.preferences.update(originalSettings.copy(folder = null))
            app.library.dao.save(book)
            app.library.dao.saveBookmark(mark)
            app.library.dao.persistProgress(PlaybackProgress(id, 0, 777, 1000))
            val before = app.library.dao.book(id)!!
            val backup = LibraryBackup(books = listOf(book.copy(title = "Older title", author = "Older author",
                series = "Known saga #9", finished = false, positionMs = 0, tracks = emptyList())),
                follows = emptyList(), feedback = emptyList())
            val repository = BackupRepository(app)
            val result = repository.restore(backup, false)
            assertEquals(0, result.added)
            assertEquals(1, result.kept)
            assertEquals(before.copy(series = "Known saga #9"), app.library.dao.book(id))
            assertTrue(app.library.dao.allBookmarks().contains(mark))
            assertTrue(audio.exists())
            assertEquals(777L, app.library.dao.savedProgress(id)!!.position)
            repository.restore(backup.copy(books = listOf(backup.books.single().copy(series = "Conflicting saga #1"))), false)
            assertEquals("Known saga #9", app.library.dao.book(id)!!.series)
        } finally {
            app.library.dao.book(id)?.let { app.library.dao.removeBook(it) }
            app.preferences.update(originalSettings)
            audio.delete()
        }
    }

    @Test fun portableRestoreReconnectsScannedFilesPreservingProgressBookmarksAndOriginals(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "app.mybooks.redesignqa")
        val app = context.applicationContext as AudiobookApp
        val root = File(context.cacheDir, "backup-reconnect-${UUID.randomUUID()}").apply { mkdirs() }
        val folder = File(root, "Book").apply { mkdirs() }
        val id = "restore-${UUID.randomUUID()}"
        val originalFolder = app.preferences.state.value
        try {
            for (name in listOf("01.wav", "02.wav")) {
                InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input ->
                    File(folder, name).outputStream().use(input::copyTo)
                }
            }
            val scanned = app.library.previewFolderRoot(DocumentFile.fromFile(root))
            val book = scanned.books.single().book.copy(id = id, trackIndex = 1, positionMs = 321, finished = true)
            val bookmark = Bookmark(id = "mark-$id", bookId = id, title = "Kept", trackIndex = 1, positionMs = 123)
            val backup = LibraryBackup(books = listOf(BackupCodec.portableBook(book)), bookmarks = listOf(bookmark), follows = emptyList(), feedback = emptyList())
            app.preferences.update(originalFolder.copy(folder = null))
            val repository = BackupRepository(app)
            assertEquals(1, repository.restore(backup, false).added)
            assertTrue(app.library.dao.book(id)!!.tracks.all { it.uri.startsWith("missing://") })
            assertEquals(1, repository.reconnectAudio(scanned.books.map { it.book.tracks }))
            val restored = app.library.dao.book(id)!!
            assertEquals(1, restored.trackIndex)
            assertEquals(321L, restored.positionMs)
            assertTrue(restored.finished)
            assertEquals(book.tracks.map { it.uri }, restored.tracks.map { it.uri })
            assertTrue(restored.tracks.none { it.managed })
            assertTrue(app.library.dao.allBookmarks().contains(bookmark))
            app.library.dao.persistProgress(PlaybackProgress(id, 0, 777, 999))
            assertEquals(1, repository.restore(backup, false).kept)
            assertEquals(777L, app.library.dao.book(id)!!.positionMs)
            app.library.removeAudio(app.library.dao.book(id)!!)
            assertTrue(File(folder, "01.wav").exists())
            assertTrue(File(folder, "02.wav").exists())
        } finally {
            app.library.dao.book(id)?.let { app.library.dao.removeBook(it) }
            app.preferences.update(originalFolder)
            root.deleteRecursively()
        }
    }
}
