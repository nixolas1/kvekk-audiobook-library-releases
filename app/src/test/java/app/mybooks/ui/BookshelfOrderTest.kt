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

    @Test fun editTargetsIncludeEmptyListsAndDefault() {
        val rows = bookshelfRows(listOf(Book("a", "A")), listOf(LibraryList("one", "One"), LibraryList("two", "Two")),
            listOf(LibraryListMembership("one", "a")), null)
        assertEquals(listOf("one", "two", "default"), rows.map { it.id })
        assertEquals(listOf(1, 0, 0), rows.map { it.books.size })
    }

    @Test fun insertionHandlesEmptyExistingAndOverlappingDestinations() {
        assertEquals(listOf("a"), insertShelfBook(emptyList(), "a", 0))
        assertEquals(listOf("b", "a", "c"), insertShelfBook(listOf("b", "c"), "a", 1))
        assertEquals(listOf("b", "a", "c"), insertShelfBook(listOf("a", "b", "c"), "a", 2))
        assertEquals(listOf("c", "a", "b"), insertShelfBook(listOf("a", "b", "c"), "c", 0))
    }

    @Test fun pendingOverlapResolvesWhenOffscreenSourceChangesOrFilterReplacesTarget() {
        val book = Book("a", "First")
        val source = BookListShelf("one", "One", listOf(book))
        val target = BookListShelf("two", "Two", listOf(book))
        val move = PendingDrop(book, source, target, listOf(book.id))
        val before = listOf(source, target)
        assertEquals(true, move.awaitingProjection(before, before))
        assertEquals(false, move.awaitingProjection(listOf(source.copy(books = emptyList()), target), listOf(target)))
        assertEquals(false, move.awaitingProjection(listOf(target), listOf(target)))
        assertEquals(false, move.awaitingProjection(before, listOf(target.copy(books = emptyList()))))
    }

    @Test fun previewMovesNeighborsAndPreservesScrolledSourceExtent() {
        val ids = listOf("a", "b", "c")
        assertEquals(listOf("b", null, "c"), previewShelfSlots(ids, "a", true, 2))
        assertEquals(listOf("b", "c", null), previewShelfSlots(ids, "a", true, null))
        assertEquals(listOf("a", "b", "c"), ids)
    }

    @Test fun destinationPreviewHasOneGapAndMatchesDropEvenWhenAlreadyOnShelf() {
        for (ids in listOf(emptyList(), listOf("b", "c"), listOf("a", "b", "c"))) {
            for (gap in 0..ids.size) {
                val slots = previewShelfSlots(ids, "a", false, gap)
                assertEquals(1, slots.count { it == null })
                assertEquals(false, "a" in slots)
                assertEquals(insertShelfBook(ids, "a", gap), slots.map { it ?: "a" })
            }
        }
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
