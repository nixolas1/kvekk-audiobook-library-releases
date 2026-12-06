package app.mybooks.data

import org.junit.Assert.*
import org.junit.Test

class LibraryListsTest {
    @Test fun trimsNamesAndRejectsBlankLongOrControlNames() {
        assertEquals("Summer", normalizedLibraryListName("  Summer  "))
        listOf("Default", " all LISTS ", "   ", "a".repeat(81), "Two\nlines").forEach { name ->
            assertThrows(IllegalArgumentException::class.java) { normalizedLibraryListName(name) }
        }
    }

    @Test fun backupRoundTripIncludesManyToManyMembershipAndOldDocumentsRemainReadable() {
        val books = listOf(Book(id = "a", title = "One"), Book(id = "b", title = "Two"))
        val lists = listOf(LibraryList("first", "First", 1), LibraryList("second", "Second", 2))
        val memberships = listOf(LibraryListMembership("first", "a"), LibraryListMembership("second", "a"), LibraryListMembership("second", "b"))
        val backup = LibraryBackup(books = books, follows = emptyList(), feedback = emptyList(), lists = lists, listMemberships = memberships)
        assertEquals(backup, BackupCodec.decode(BackupCodec.encode(backup)))
        val old = """{"books":[],"follows":[],"feedback":[]}"""
        assertTrue(BackupCodec.decode(old).lists.isEmpty())
        assertTrue(BackupCodec.decode(old).listMemberships.isEmpty())
    }

    @Test fun backupRejectsDanglingAndDuplicateMembershipBeforeRestore() {
        val backup = LibraryBackup(books = listOf(Book(id = "a", title = "One")), follows = emptyList(), feedback = emptyList(),
            lists = listOf(LibraryList("list", "List", 1)))
        val good = LibraryListMembership("list", "a")
        listOf(listOf(good, good), listOf(good.copy(bookId = "missing")), listOf(good.copy(listId = "missing"))).forEach {
            assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode(BackupCodec.encode(backup.copy(listMemberships = it))) }
        }
    }

    @Test fun backupRejectsReservedDefaultListId() {
        val backup = LibraryBackup(books = listOf(Book(id = "book", title = "One")), follows = emptyList(), feedback = emptyList(),
            lists = listOf(LibraryList("default", "Custom list", 1)), listMemberships = listOf(LibraryListMembership("default", "book")))
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode(BackupCodec.encode(backup)) }
    }

    @Test fun legacyAliasSharesMembershipButAnotherRecordingRemainsIndependent() {
        val saved = Book(id = "saved", title = "Dune", author = "Frank Herbert", sourceId = "audible", sourceBookId = "asin")
        val downloaded = saved.copy(id = "downloaded", sourceId = "audiobookbay", sourceBookId = "release", acquisitionUri = "magnet:fixture")
        val unrelated = saved.copy(id = "other", sourceId = "libro", sourceBookId = "other")
        val memberships = expandLibraryListMemberships(listOf(saved, downloaded, unrelated), listOf(LibraryListMembership("list", "saved")))
        assertEquals(setOf("saved", "downloaded"), memberships.map { it.bookId }.toSet())
    }
}
