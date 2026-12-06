package app.mybooks.sources.libro

import app.mybooks.sources.CatalogBook
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class LibroAcquisitionRefreshTest {
    private val wanted = "9780593825969"
    private fun book(isbn: String) = CatalogBook(LibroSource.ID, isbn, "Fixture title", "Fixture author")
    private class Account : LibroAccountUi {
        var signedIn = true
        var session = 1L
        var books = emptyList<CatalogBook>()
        var failure = false
        var libraryCalls = 0
        var formatCalls = 0
        var duringLibrary: (() -> Unit)? = null
        override fun isSignedIn() = signedIn
        override fun sessionKey() = session
        override suspend fun signIn(email: String, password: String) { signedIn = true; session++ }
        override fun disconnect() { signedIn = false; session++ }
        override suspend fun library(): List<CatalogBook> {
            libraryCalls++
            yield()
            duringLibrary?.invoke()
            if (failure) error("Synthetic outage")
            return books
        }
        override suspend fun supportsDownload(isbn: String): Boolean { formatCalls++; return true }
    }
    @Test fun ownedDownloadedAndUncertainStatesNeverAdvertiseRepurchase() {
        listOf(LibroAcquisitionState.READY, LibroAcquisitionState.FILES, LibroAcquisitionState.ERROR, LibroAcquisitionState.CHECKING).forEach {
            assertFalse(it.mayOfferPurchase())
        }
        assertTrue(LibroAcquisitionState.NOT_OWNED.mayOfferPurchase())
        assertTrue(LibroAcquisitionState.DISCONNECTED.mayOfferPurchase())
        assertFalse(LibroAcquisitionState.DISCONNECTED.mayOfferPurchase(hasAudio = true))
        assertFalse(LibroAcquisitionState.NOT_OWNED.mayOfferPurchase(hasAudio = true))
    }
    @Test fun returningFromPurchaseRefreshesExactOwnershipAndOffersDownloadWithoutAutoQueue() = runBlocking {
        val account = Account()
        val refresh = LibroAcquisitionRefresh(account)
        refresh.resumed() // Initial lifecycle attachment must not request a second snapshot.
        assertEquals(LibroAcquisitionState.NOT_OWNED, refresh.check(wanted, refresh.changes.value))
        account.books = listOf(book(wanted))
        refresh.stopped(); refresh.stopped() // Several visible cards observe the same background event.
        refresh.resumed(); refresh.resumed()
        assertEquals(1L, refresh.changes.value)
        assertEquals(LibroAcquisitionState.READY, refresh.check(wanted, refresh.changes.value))
        assertEquals(2, account.libraryCalls)
        assertEquals(1, account.formatCalls)
    }
    @Test fun manualCheckRetriesAnOutageAndNeverTreatsFailureAsNotOwned() = runBlocking {
        val account = Account().apply { failure = true }
        val refresh = LibroAcquisitionRefresh(account)
        assertEquals(LibroAcquisitionState.ERROR, refresh.check(wanted, 0))
        account.failure = false; account.books = listOf(book(wanted))
        refresh.refresh()
        assertEquals(LibroAcquisitionState.READY, refresh.check(wanted, refresh.changes.value))
        assertEquals(2, account.libraryCalls)
    }
    @Test fun sharedRefreshReadsLibraryOnceForSeveralVisibleRecordings() = runBlocking {
        val account = Account().apply { books = listOf(book(wanted)) }
        val refresh = LibroAcquisitionRefresh(account)
        val results = listOf(async { refresh.check(wanted, 0) }, async { refresh.check("9781399709927", 0) }).awaitAll()
        assertEquals(listOf(LibroAcquisitionState.READY, LibroAcquisitionState.NOT_OWNED), results)
        assertEquals(1, account.libraryCalls)
        assertEquals(1, account.formatCalls)
    }
    @Test fun reopeningAfterSnapshotExpiresRechecksAnOutsidePurchase() = runBlocking {
        var time = 0L
        val account = Account()
        val refresh = LibroAcquisitionRefresh(account, nowMs = { time })
        assertEquals(LibroAcquisitionState.NOT_OWNED, refresh.check(wanted, 0))
        account.books = listOf(book(wanted))
        time = 119_999L
        assertEquals(LibroAcquisitionState.NOT_OWNED, refresh.check(wanted, 0))
        time = 120_000L
        assertEquals(LibroAcquisitionState.READY, refresh.check(wanted, 0))
        assertEquals(2, account.libraryCalls)
    }
    @Test fun anotherRecordingWithSameTitleNeverGrantsAccess() = runBlocking {
        val account = Account().apply { books = listOf(book("9781399709927")) }
        val refresh = LibroAcquisitionRefresh(account)
        assertEquals(LibroAcquisitionState.NOT_OWNED, refresh.check(wanted, 0))
        assertEquals(0, account.formatCalls)
    }
    @Test fun disconnectOrChangedAccountDuringRequestCannotLeaveReadyState() = runBlocking {
        val account = Account().apply { books = listOf(book(wanted)); duringLibrary = { disconnect() } }
        assertEquals(LibroAcquisitionState.DISCONNECTED, LibroAcquisitionRefresh(account).check(wanted, 0))
        assertEquals(0, account.formatCalls)
        val changed = Account().apply { books = listOf(book(wanted)); duringLibrary = { session++ } }
        assertEquals(LibroAcquisitionState.ERROR, LibroAcquisitionRefresh(changed).check(wanted, 0))
        assertEquals(0, changed.formatCalls)
    }
    @Test fun cancellationIsNotReportedAsMissingOwnershipAndNextCheckCanRetry() = runBlocking {
        val account = Account().apply { duringLibrary = { throw CancellationException("Fixture cancellation") } }
        val refresh = LibroAcquisitionRefresh(account)
        try { refresh.check(wanted, 0); fail() } catch (_: CancellationException) { }
        account.duringLibrary = null; account.books = listOf(book(wanted))
        assertEquals(LibroAcquisitionState.READY, refresh.check(wanted, 0))
    }
    @Test fun shelfAlreadyHasOwnershipSnapshotAndSkipsDuplicateLibraryReads() = runBlocking {
        val account = Account()
        assertEquals(LibroAcquisitionState.READY, LibroAcquisitionRefresh(account).check(wanted, 0, knownOwned = true))
        assertEquals(0, account.libraryCalls)
        assertEquals(1, account.formatCalls)
    }
}
