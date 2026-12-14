package app.mybooks.data

import androidx.sqlite.db.SupportSQLiteDatabase

private const val MAX_ROW_BYTES = 1792 * 1024
private val libraryTables = listOf("books", "follows", "discovery_feedback", "discovery_cache",
    "playback_progress", "bookmarks", "library_lists", "library_list_memberships")

private fun rowBytes(db: SupportSQLiteDatabase, table: String, prefix: String = ""): String {
    val columns = db.query("PRAGMA table_info(`$table`)").use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
    }
    return columns.joinToString(" + ") { "coalesce(length(CAST($prefix`$it` AS BLOB)), 0)" }
}

/** Check the final serialized row on the writer connection, including partial DAO updates.
 * TEMP triggers are recreated after migrations and never alter the on-disk schema. */
internal fun installLibraryRowGuards(db: SupportSQLiteDatabase) {
    for (table in libraryTables) {
        val bytes = rowBytes(db, table, "NEW.")
        for (operation in listOf("INSERT", "UPDATE")) {
            db.execSQL("CREATE TEMP TRIGGER IF NOT EXISTS `guard_${table}_$operation` " +
                "BEFORE $operation ON main.`$table` WHEN $bytes > $MAX_ROW_BYTES " +
                "BEGIN SELECT RAISE(ABORT, 'Library record too large to read safely.'); END")
        }
    }
}

/** Bound row payloads without bringing their text into a CursorWindow. Never changes stored data. */
internal fun checkLibraryRowSizes(db: SupportSQLiteDatabase, maxRowBytes: Int = MAX_ROW_BYTES) {
    for (table in libraryTables) {
        val bytes = rowBytes(db, table)
        db.query("SELECT 1 FROM `$table` WHERE $bytes > $maxRowBytes LIMIT 1").use {
            check(!it.moveToFirst()) { "Library contains a record too large to read safely." }
        }
    }
}
