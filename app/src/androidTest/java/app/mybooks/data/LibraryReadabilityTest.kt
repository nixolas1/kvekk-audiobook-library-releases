package app.mybooks.data

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** In-memory ordinary records only. A small test limit exercises the production SQL check. */
class LibraryReadabilityTest {
    @Test fun oversizedInsertsAndTrackUpdatesLeaveLibraryReadable() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        try {
            val sqlite = db.openHelper.writableDatabase
            installLibraryRowGuards(sqlite)
            val dao = db.library()
            val book = Book(title = "Original", tracks = listOf(AudioTrack("content://original", "Part")))
            dao.save(book)
            val oversized = listOf(AudioTrack("content://other", "界".repeat(620_000)))
            try {
                dao.save(Book(title = "Too large", tracks = oversized))
                fail("Oversized insert succeeded")
            } catch (_: android.database.sqlite.SQLiteConstraintException) { }
            try {
                dao.updateTracks(book.id, oversized)
                fail("Oversized update succeeded")
            } catch (_: android.database.sqlite.SQLiteConstraintException) { }
            checkLibraryRowSizes(sqlite)
            assertEquals(book.tracks, dao.storedBooks().single().tracks)
        } finally { db.close() }
    }

    @Test fun everyTableIsCheckedWithoutChangingOriginalText() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        try {
            val sqlite = db.openHelper.writableDatabase
            val tables = listOf("books", "follows", "discovery_feedback", "discovery_cache",
                "playback_progress", "bookmarks", "library_lists", "library_list_memberships")
            checkLibraryRowSizes(sqlite)
            // Separate fixture tables retain the production table names and ordinary UTF-8 text.
            // Roll each schema change back before the next case; library.db is never opened.
            for (table in tables) {
                sqlite.beginTransaction()
                try {
                    sqlite.execSQL("DROP TABLE `$table`")
                    sqlite.execSQL("CREATE TABLE `$table` (first TEXT, second TEXT)")
                    val original = "Bøker på norsk"
                    sqlite.execSQL("INSERT INTO `$table` VALUES (?, ?)", arrayOf(original, original))
                    checkLibraryRowSizes(sqlite, maxRowBytes = 100)
                    try {
                        checkLibraryRowSizes(sqlite, maxRowBytes = 20)
                        fail("Expected the combined UTF-8 row size in $table to be checked")
                    } catch (_: IllegalStateException) { }
                    sqlite.query("SELECT first, second FROM `$table`").use {
                        assertTrue(it.moveToFirst())
                        assertEquals(original, it.getString(0))
                        assertEquals(original, it.getString(1))
                    }
                } finally { sqlite.endTransaction() }
            }
        } finally { db.close() }
    }
}
