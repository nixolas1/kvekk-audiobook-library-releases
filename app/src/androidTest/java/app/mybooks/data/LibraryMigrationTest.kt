package app.mybooks.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Uses its own throwaway database name, never `library.db`, but still run it only on a disposable emulator.
 */
@RunWith(AndroidJUnit4::class)
class LibraryMigrationTest {
    private val name = "library-migration-test.db"

    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), LibraryDatabase::class.java)

    @Test fun version5AddsEmptyListsAndCascadesMembershipWithoutDeletingBooks() {
        helper.createDatabase(name, 5).close()
        val db = helper.runMigrationsAndValidate(name, 6, true, MIGRATION_5_6)
        db.execSQL("INSERT INTO library_lists (id,name,createdAt) VALUES ('list','List',1)")
        db.query("SELECT COUNT(*) FROM library_list_memberships").use { assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)) }
        db.execSQL("DELETE FROM library_lists WHERE id='list'")
        db.close()
    }

    @Test fun version4KeepsProgressAndDoesNotInventDownloadProvenance() {
        helper.createDatabase(name, 4).apply {
            execSQL("INSERT INTO books (id,title,author,description,coverUrl,sourceId,sourceBookId,series,tracks,trackIndex,positionMs,finished,addedAt,lastPlayedAt,acquisitionId,acquisitionUri,acquisitionKind,durationMs,sizeBytes,releaseDate,narrator) " +
                "VALUES ('existing','Title','Author','',NULL,'goodreads','42',NULL,'[]',0,1234,1,10,20,'old-job','magnet:?xt=fixture','TORRENT',5000,6000,NULL,NULL)")
            execSQL("INSERT INTO playback_progress (bookId,track,position,playedAt) VALUES ('existing',0,2345,30)")
            close()
        }
        val db = helper.runMigrationsAndValidate(name, 6, true, MIGRATION_4_5, MIGRATION_5_6)
        db.query("SELECT acquisitionSourceId,sourceId,acquisitionId,finished,positionMs FROM books WHERE id='existing'").use {
            assertTrue(it.moveToFirst())
            assertTrue("Legacy torrent origin is unknown", it.isNull(0))
            assertEquals("goodreads", it.getString(1)); assertEquals("old-job", it.getString(2))
            assertEquals(1, it.getInt(3)); assertEquals(1234L, it.getLong(4))
        }
        db.query("SELECT position FROM playback_progress WHERE bookId='existing'").use {
            assertTrue(it.moveToFirst()); assertEquals(2345L, it.getLong(0))
        }
    }

    @Test fun version1RowsSurviveWithUnknownMetadata() {
        val tracks = """[{"uri":"file:///a.m4b","name":"a.m4b","duration":5000,"managed":true,"offline":false}]"""
        helper.createDatabase(name, 1).apply {
            execSQL("INSERT INTO books (id,title,author,description,coverUrl,sourceId,sourceBookId,series,tracks,trackIndex,positionMs,finished,addedAt,lastPlayedAt,acquisitionId,acquisitionUri,acquisitionKind) " +
                "VALUES ('b1','Title','Author','Desc','https://c','audible','ASIN000001','Series #1','$tracks',2,1234,1,10,20,'job','src','HTTP')")
            execSQL("INSERT INTO follows (kind,name) VALUES ('author','Someone')")
            close()
        }
        val db = helper.runMigrationsAndValidate(name, 2, true, MIGRATION_1_2)
        db.query("SELECT * FROM books WHERE id='b1'").use { c ->
            assertTrue(c.moveToFirst())
            fun text(col: String) = c.getString(c.getColumnIndexOrThrow(col))
            fun long(col: String) = c.getLong(c.getColumnIndexOrThrow(col))
            assertEquals("Title", text("title")); assertEquals("Author", text("author")); assertEquals("Series #1", text("series"))
            assertEquals(tracks, text("tracks")); assertEquals(2, long("trackIndex")); assertEquals(1234, long("positionMs"))
            assertEquals(1, long("finished")); assertEquals(10, long("addedAt")); assertEquals(20, long("lastPlayedAt"))
            assertEquals("job", text("acquisitionId")); assertEquals("HTTP", text("acquisitionKind"))
            assertEquals(0, long("durationMs")); assertEquals(0, long("sizeBytes"))
            assertTrue(c.isNull(c.getColumnIndexOrThrow("releaseDate"))); assertTrue(c.isNull(c.getColumnIndexOrThrow("narrator")))
        }
        db.query("SELECT COUNT(*) FROM follows").use { assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0)) }
        // Pre-migration track JSON has no size; it must still decode as unknown.
        assertEquals(0L, TrackConverter().decode(tracks).single().sizeBytes)
    }
}
