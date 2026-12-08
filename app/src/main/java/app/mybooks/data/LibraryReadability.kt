package app.mybooks.data

import androidx.sqlite.db.SupportSQLiteDatabase

/** Bound row payloads without bringing their text into a CursorWindow. Never changes stored data. */
internal fun checkLibraryRowSizes(db: SupportSQLiteDatabase, maxRowBytes: Int = 1792 * 1024) {
    val tables = listOf("books", "follows", "discovery_feedback", "discovery_cache",
        "playback_progress", "bookmarks", "library_lists", "library_list_memberships")
    for (table in tables) {
        val columns = db.query("PRAGMA table_info(`$table`)").use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
        }
        val bytes = columns.joinToString(" + ") { "coalesce(length(CAST(`$it` AS BLOB)), 0)" }
        db.query("SELECT 1 FROM `$table` WHERE $bytes > $maxRowBytes LIMIT 1").use {
            check(!it.moveToFirst()) { "Library contains a record too large to read safely." }
        }
    }
}
