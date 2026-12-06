package app.mybooks.playback

import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ListeningActivityPersistenceTest {
    @Test fun checkpointsCoalesceAndClearAndPauseRemainDurable() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val ledger = ListeningActivityRepository.get(app)
        val book = Book(id = "activity-persistence-fixture", title = "Persistence fixture", finished = true)
        app.library.dao.save(book)
        try {
            ledger.clear(); ledger.setEnabled(true)
            val start = java.time.LocalDate.now().atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            repeat(120) { ledger.recordInterval(book.id, 5000, start + it * 5000) }
            ledger.checkpoint()
            assertEquals(600_000L, ledger.state.value.days.sumOf { it.durationMs })
            SQLiteDatabase.openDatabase(app.getDatabasePath("listening-activity-v1.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT COUNT(*),SUM(durationMs) FROM activity_slices", null).use { cursor ->
                    assertTrue(cursor.moveToFirst()); assertEquals(1, cursor.getInt(0)); assertEquals(600_000L, cursor.getLong(1))
                }
            }
            val manual = ledger.recordCompletion(book, automatic = false)
            ledger.checkpoint(); assertEquals(1, ledger.state.value.completions.size)
            ledger.undoManualCompletions(setOf(manual)); ledger.checkpoint()
            assertTrue(ledger.state.value.completions.isEmpty())
            ledger.setEnabled(false); ledger.recordInterval(book.id, 5000, System.currentTimeMillis())
            ledger.checkpoint(); assertEquals(600_000L, ledger.state.value.days.sumOf { it.durationMs })
            ledger.clear(); ledger.checkpoint()
            assertFalse(ledger.state.value.enabled)
            assertTrue(ledger.state.value.days.isEmpty())
            assertTrue(app.library.dao.book(book.id)!!.finished)
        } finally { ledger.setEnabled(true); ledger.clear(); app.library.dao.removeBook(book) }
    }
}
