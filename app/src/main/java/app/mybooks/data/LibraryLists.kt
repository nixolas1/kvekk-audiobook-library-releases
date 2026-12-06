package app.mybooks.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
@Entity(tableName = "library_lists")
data class LibraryList(@PrimaryKey val id: String = UUID.randomUUID().toString(), val name: String,
    val createdAt: Long = System.currentTimeMillis())

@Serializable
@Entity(tableName = "library_list_memberships", primaryKeys = ["listId", "bookId"],
    indices = [Index("bookId")], foreignKeys = [
        ForeignKey(entity = LibraryList::class, parentColumns = ["id"], childColumns = ["listId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = Book::class, parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE),
    ])
data class LibraryListMembership(val listId: String, val bookId: String)

internal fun normalizedLibraryListName(name: String): String = name.trim().also {
    require(!it.equals("Default", ignoreCase = true) && !it.equals("All lists", ignoreCase = true)) { "Choose a name other than Default or All lists." }
    require(it.isNotEmpty() && it.length <= 80 && it.none { char -> char.isISOControl() }) { "Use a list name between 1 and 80 characters." }
}

val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS library_lists (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, createdAt INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS library_list_memberships (listId TEXT NOT NULL, bookId TEXT NOT NULL, PRIMARY KEY(listId, bookId), FOREIGN KEY(listId) REFERENCES library_lists(id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(bookId) REFERENCES books(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_library_list_memberships_bookId ON library_list_memberships(bookId)")
    }
}

/** Only the same narrowly matched legacy save/download pair shares list presentation. */
internal fun expandLibraryListMemberships(books: List<Book>, memberships: List<LibraryListMembership>): List<LibraryListMembership> {
    if (memberships.isEmpty()) return emptyList()
    val aliases = libraryIdentityAliases(books)
    return memberships.flatMap { membership ->
        val alias = aliases[membership.bookId]
        if (alias == null) listOf(membership) else listOf(membership, membership.copy(bookId = alias))
    }.distinct()
}
