package app.mybooks.playback

import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.ActivityDatabase
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ListeningActivityMigrationTest {
    @Test fun previousLedgerKeepsMeasuredTotalsAndUnknownLegacyHours() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "app.mybooks.redesignqa")
        val name = "heatmap-migration-${java.util.UUID.randomUUID()}.db"
        val path = context.getDatabasePath(name)
        try {
            SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
                db.execSQL("CREATE TABLE activity_meta(id INTEGER PRIMARY KEY,startedAt INTEGER NOT NULL,enabled INTEGER NOT NULL,startedDay TEXT NOT NULL)")
                db.execSQL("CREATE TABLE activity_slices(id TEXT PRIMARY KEY,session TEXT NOT NULL,bookId TEXT NOT NULL,title TEXT NOT NULL,day TEXT NOT NULL,startedAt INTEGER NOT NULL,durationMs INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE activity_completions(id TEXT PRIMARY KEY,workKey TEXT NOT NULL,day TEXT NOT NULL,kind TEXT NOT NULL,bookId TEXT,title TEXT NOT NULL DEFAULT '',completedAt INTEGER,sessionId TEXT)")
                db.execSQL("INSERT INTO activity_meta VALUES(1,1234,0,'2026-12-01')")
                db.execSQL("INSERT INTO activity_slices VALUES('legacy','session','book','Saved book','2026-12-01',1234,125000)")
                db.execSQL("INSERT INTO activity_completions VALUES('completion','work','2026-12-01','playback','book','Saved book',2345,'session')")
                db.version = 2
            }
            ActivityDatabase(context, name).use { helper ->
                val db = helper.writableDatabase
                assertEquals(3, db.version)
                db.rawQuery("SELECT session,title,durationMs,hour FROM activity_slices", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("session", cursor.getString(0)); assertEquals("Saved book", cursor.getString(1))
                    assertEquals(125_000L, cursor.getLong(2)); assertTrue(cursor.isNull(3))
                    assertFalse(cursor.moveToNext())
                }
                db.rawQuery("SELECT enabled,startedAt FROM activity_meta", null).use { cursor ->
                    assertTrue(cursor.moveToFirst()); assertEquals(0, cursor.getInt(0)); assertEquals(1234L, cursor.getLong(1))
                }
                db.rawQuery("SELECT id,sessionId FROM activity_completions", null).use { cursor ->
                    assertTrue(cursor.moveToFirst()); assertEquals("completion", cursor.getString(0)); assertEquals("session", cursor.getString(1))
                }
            }
        } finally { context.deleteDatabase(name) }
    }
}
