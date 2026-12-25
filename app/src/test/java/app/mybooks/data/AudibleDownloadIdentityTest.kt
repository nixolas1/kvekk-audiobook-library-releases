package app.mybooks.data

import org.junit.Assert.*
import org.junit.Test

class AudibleDownloadIdentityTest {
    @Test fun resumedVariantAttachesToSavedRecordingWithoutLosingHistory() {
        val saved = Book(title = "Book", acquisitionUri = "audible:B000000001.portable", acquisitionKind = "AAXC", positionMs = 4000)
        assertEquals(saved, matchingDownloadBook(listOf(saved), "new-job", "Book", "audible:B000000001.enhanced", "AAXC"))
        assertNull(matchingDownloadBook(listOf(saved), "new-job", "Book", "audible:B000000002.enhanced", "AAXC"))
        assertNull(matchingDownloadBook(listOf(saved), "new-job", "Other book", "audible:B000000001.enhanced", "AAXC"))
    }

    // ---- Newest added ranking for a refreshed provider library ----
    private val related = setOf("audible", "audible.owned")
    private fun remote(asin: String, title: String, author: String = "Author", purchasedAt: Long? = null) =
        SourceLibraryBook(Book(title = title, author = author, sourceId = "audible.owned", sourceBookId = asin), purchasedAt)

    @Test fun purchasedSavedBookRisesToTheTopWhileOwnedAndUnrelatedRowsKeepTheirDates() {
        val now = 1_700_000_000_000L + 7 * 3_600_000L
        val purchased = now - 3_600_000L
        val saved = Book(id = "saved", title = "Dune", author = "Frank Herbert", sourceId = "audible", sourceBookId = "B002V02KPU", addedAt = now - 30 * 86_400_000L)
        val owned = Book(id = "owned", title = "Older", author = "A", sourceId = "audible.owned", sourceBookId = "B000000001", addedAt = now - 20 * 86_400_000L)
        val newerSave = Book(id = "newer", title = "Newer save", author = "B", sourceId = "goodreads", sourceBookId = "1", addedAt = now - 2 * 3_600_000L)
        val saves = planSourceMerge(listOf(saved, owned, newerSave),
            listOf(remote("B002V02KPU", "Dune", "Frank Herbert", purchased), remote("B000000001", "Older", "A", now - 40 * 86_400_000L)), related, now)
        val promoted = saves.single { it.id == "saved" }
        assertEquals("audible.owned", promoted.sourceId); assertEquals("B002V02KPU", promoted.sourceBookId)
        assertEquals(purchased, promoted.addedAt)
        // A routine re-sync of an already-owned row never moves it.
        assertEquals(now - 20 * 86_400_000L, saves.single { it.id == "owned" }.addedAt)
        assertEquals(listOf("saved", "newer", "owned"), sortedLibrary(saves + newerSave, LibrarySort.ADDED, "").map { it.id })
    }

    @Test fun dateOnlyOrStalePurchaseInstantsStillPutAFreshlyOwnedBookmarkOnTop() {
        val now = 1_700_000_000_000L
        val dayOnly = java.time.LocalDate.parse("2023-11-14").atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        val saved = Book(id = "saved", title = "Dune", author = "Frank Herbert", sourceId = "audible", sourceBookId = "B002V02KPU", addedAt = now - 86_400_000L)
        assertTrue(dayOnly > saved.addedAt && dayOnly < now)
        assertEquals(now, planSourceMerge(listOf(saved), listOf(remote("B002V02KPU", "Dune", "Frank Herbert", dayOnly)), related, now).single().addedAt)
        // An instant older than the bookmark cannot be the acquisition the listener just made.
        assertEquals(now, planSourceMerge(listOf(saved), listOf(remote("B002V02KPU", "Dune", "Frank Herbert", now - 2 * 86_400_000L)), related, now).single().addedAt)
        assertEquals(now, planSourceMerge(listOf(saved), listOf(remote("B002V02KPU", "Dune", "Frank Herbert")), related, now).single().addedAt)
    }

    @Test fun ownedRowsOnlyMoveForAStrictlyNewerRealPurchaseInstant() {
        val now = 1_700_000_000_000L
        val owned = Book(id = "owned", title = "Older", author = "A", sourceId = "audible.owned", sourceBookId = "B000000001", addedAt = 300)
        assertEquals(300L, planSourceMerge(listOf(owned), listOf(remote("B000000001", "Older", "A", 200L)), related, now).single().addedAt)
        assertEquals(400L, planSourceMerge(listOf(owned), listOf(remote("B000000001", "Older", "A", 400L)), related, now).single().addedAt)
        // A provider clock ahead of this device is not a newer purchase.
        assertEquals(300L, planSourceMerge(listOf(owned), listOf(remote("B000000001", "Older", "A", now + 60_000L)), related, now).single().addedAt)
        assertEquals("owned", planSourceMerge(listOf(owned), listOf(remote("B000000001", "Older", "A")), related, now).single().id)
    }

    @Test fun newRowsWithoutPurchaseInstantsKeepTheProviderOrderInsteadOfTheAlphabet() {
        val now = 1_700_000_000_000L
        val saves = planSourceMerge(emptyList(), listOf(remote("B3", "C title"), remote("B2", "A title"), remote("B1", "B title")), related, now)
        assertEquals(listOf(now, now - 1, now - 2), saves.map { it.addedAt })
        assertEquals(listOf("B3", "B2", "B1"), sortedLibrary(saves, LibrarySort.ADDED, "").map { it.sourceBookId })
        val sameInstant = planSourceMerge(emptyList(), listOf(remote("B3", "C title", purchasedAt = 500L), remote("B2", "A title", purchasedAt = 500L)), related, now)
        assertEquals(listOf("B3", "B2"), sortedLibrary(sameInstant, LibrarySort.ADDED, "").map { it.sourceBookId })
    }

    @Test fun readStatusBookmarkIsPromotedByWorkInsteadOfDuplicating() {
        val now = 1_700_000_000_000L
        val read = Book(id = "read", title = "Dune", author = "Frank Herbert", sourceId = "goodreads", sourceBookId = "42", finished = true, addedAt = READ_STATUS_ADDED_AT)
        val other = Book(id = "other", title = "Other", author = "X", sourceId = "goodreads", sourceBookId = "7", finished = true, addedAt = READ_STATUS_ADDED_AT)
        val saves = planSourceMerge(listOf(read, other), listOf(remote("B002V02KPU", "Dune", "Frank Herbert", now - 5_000L)), related, now)
        val promoted = saves.single()
        assertEquals("read", promoted.id); assertEquals("audible.owned", promoted.sourceId); assertEquals("B002V02KPU", promoted.sourceBookId)
        assertEquals(now - 5_000L, promoted.addedAt); assertEquals(true, promoted.finished)
        assertEquals(false, promoted.isReadStatusOnly)
    }
}
