package app.mybooks.data

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryHardeningTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), LibraryDatabase::class.java)
    @Test fun version3UpgradeKeepsLibraryAndAddsDurableProgressAndBookmarks() = runBlocking {
        val name = "hardening-migration.db"
        helper.createDatabase(name, 3).apply {
            execSQL("INSERT INTO books (id,title,author,description,tracks,trackIndex,positionMs,finished,addedAt,lastPlayedAt,durationMs,sizeBytes) VALUES ('one','Title','Author','','[]',0,456,0,1,2,0,0)")
            close()
        }
        helper.runMigrationsAndValidate(name, 4, true, MIGRATION_3_4).close()
        val db = Room.databaseBuilder(context, LibraryDatabase::class.java, name).addMigrations(MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6).build()
        try {
            val dao = db.library()
            assertEquals(456, dao.book("one")!!.positionMs)
            dao.persistProgress(PlaybackProgress("one", 2, 9999, 100))
            assertEquals(9999, dao.book("one")!!.positionMs)
            dao.saveBookmark(Bookmark(id = "m", bookId = "one", title = "A", trackIndex = 2, positionMs = 9999))
            dao.save(dao.book("one")!!.copy(title = "Updated"))
            assertEquals(1, dao.allBookmarks().size) // Upsert must not trigger REPLACE cascade.
            assertEquals(9999, dao.allBooks().single().positionMs)
        } finally { db.close(); context.deleteDatabase(name) }
    }
    @Test fun tickingProgressDoesNotInvalidateBookList() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        try {
            val dao = db.library(); dao.save(Book(id = "one", title = "Title"))
            val emissions = mutableListOf<List<Book>>()
            val collect = launch { dao.observeBooks().collect { emissions += it } }
            withTimeout(5000) { while (emissions.isEmpty()) delay(10) }
            repeat(20) { dao.persistProgress(PlaybackProgress("one", 0, it * 1000L, it.toLong())) }
            delay(200)
            assertEquals(1, emissions.size)
            assertEquals(19000, dao.book("one")!!.positionMs)
            collect.cancelAndJoin()
        } finally { db.close() }
    }
    @Test fun concurrentAddsAndBackupMergePreserveCurrentProgress() = runBlocking {
        val app = context.applicationContext as AudiobookApp
        assumeTrue(app.packageName.endsWith("hardeningqa"))
        val repo = app.library; val id = "hardening-book"
        try {
            val results = coroutineScope { (1..10).map { async(Dispatchers.IO) { repo.add(Book(id = "$id-$it", title = "Fixture", sourceId = "fixture", sourceBookId = id)) } }.awaitAll() }
            assertEquals(1, results.distinct().size)
            val currentId = results.first(); repo.dao.progress(currentId, 0, 9999, 100)
            val backup = LibraryBackup(books = listOf(Book(id = id, title = "Older", sourceId = "fixture", sourceBookId = id, positionMs = 1)), follows = emptyList(), feedback = emptyList())
            val result = BackupRepository(app).restore(backup, false)
            assertEquals(0, result.added); assertEquals(1, result.kept)
            assertEquals(9999, repo.dao.book(currentId)!!.positionMs)
        } finally { repo.dao.allBooks().filter { it.sourceId == "fixture" }.forEach { repo.dao.removeBook(it) } }
    }
    @Test fun portableBackupRestoresOnFreshLibraryWithoutCredentialsOrFileDeletionRights() = runBlocking {
        val app = context.applicationContext as AudiobookApp
        assumeTrue(app.packageName.endsWith("hardeningqa"))
        val id = "backup-fixture"; val mark = "backup-mark"
        val file = java.io.File(context.cacheDir, "roundtrip-backup.json")
        try {
            app.library.dao.save(Book(id = id, title = "Fixture", positionMs = 12345, tracks = listOf(AudioTrack("file:///private/original.m4b", "Original.m4b", managed = true)), acquisitionUri = "https://example.com/?token=secret"))
            app.library.dao.saveBookmark(Bookmark(id = mark, bookId = id, title = "Remember", note = "A note", trackIndex = 0, positionMs = 1234))
            val repository = BackupRepository(app)
            repository.write(android.net.Uri.fromFile(file), repository.create())
            assertFalse(file.readText().contains("token=secret"))
            app.library.dao.removeBook(app.library.dao.book(id)!!)
            assertFalse(app.library.dao.allBookmarks().any { it.id == mark })
            repository.restore(repository.read(android.net.Uri.fromFile(file)), false)
            val book = app.library.dao.book(id)!!
            assertEquals(12345, book.positionMs)
            assertFalse(book.tracks.single().managed)
            assertTrue(book.tracks.single().uri.startsWith("missing:"))
            assertEquals("A note", app.library.dao.allBookmarks().single { it.id == mark }.note)
        } finally { app.library.dao.book(id)?.let { app.library.dao.removeBook(it) }; file.delete() }
    }

    @Test fun attachingAudioPreservesConcurrentProgressAndCompletion() = runBlocking {
        val app = context.applicationContext as AudiobookApp
        assumeTrue(app.packageName.endsWith("hardeningqa"))
        val id = "download-attachment-fixture"
        try {
            app.library.dao.save(Book(id = id, title = "Fixture", acquisitionId = "fixture-job", finished = true))
            coroutineScope {
                launch { repeat(30) { app.library.dao.persistPlayback(id, 0, it * 1000L, it.toLong()) } }
                launch { app.library.acceptDownload("fixture-job", "Fixture", "https://example.test/audio", "HTTP",
                    listOf(AudioTrack("file:///fixture.m4b", "fixture.m4b", durationMs = 60000, sizeBytes = 1000))) }
            }
            val saved = app.library.dao.book(id)!!
            assertEquals(29000, saved.positionMs)
            assertTrue(saved.finished)
            assertEquals("fixture.m4b", saved.tracks.single().name)
        } finally { app.library.dao.book(id)?.let { app.library.dao.removeBook(it) } }
    }

}
