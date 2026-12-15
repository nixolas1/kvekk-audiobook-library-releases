package app.mybooks.ui

import app.mybooks.data.Book
import app.mybooks.data.LibraryList
import app.mybooks.data.LibraryListMembership
import org.junit.Assert.assertEquals
import org.junit.Test

class BookshelfOrderTest {
    @Test fun overlappingMembershipAndDefault() {
        val books = listOf(Book("a", "First"), Book("b", "Second"))
        val lists = listOf(LibraryList("one", "One"), LibraryList("two", "Two"))
        val members = lists.map { LibraryListMembership(it.id, "a") }
        val shelves = bookshelfRows(books, lists, members, null)
        assertEquals(listOf("one", "two", "default"), shelves.map { it.id })
        assertEquals(listOf("a", "a", "b"), shelves.map { it.books.single().id })
        assertEquals(listOf(shelves[1]), bookshelfRows(books, lists, members, "two"))
    }

    @Test fun firstFilteredReorderKeepsHiddenBookOrShelfInPlace() {
        assertEquals(listOf("c", "b", "a"),
            mergeShelfOrder(emptyList(), listOf("a", "b", "c"), listOf("c", "a")))
    }

    @Test fun filteredReorderPreservesHiddenSlotsAndAppendsNewBooks() {
        assertEquals(listOf("c", "hidden", "a", "new"),
            mergeShelfOrder(listOf("a", "hidden", "c"), listOf("new", "hidden", "c", "a"), listOf("c", "a", "new")))
    }
}
