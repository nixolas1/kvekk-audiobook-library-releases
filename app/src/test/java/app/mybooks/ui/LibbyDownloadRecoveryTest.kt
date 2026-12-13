package app.mybooks.ui

import app.mybooks.data.Book
import app.mybooks.downloads.LibbyReference
import app.mybooks.downloads.LibbyDownloadMethod
import app.mybooks.downloads.TransferJob
import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.TransferStates
import app.mybooks.sources.libby.LibbyLoan
import org.junit.Assert.*
import org.junit.Test

class LibbyDownloadRecoveryTest {
    private val ref = LibbyReference.encode("private-card", "42")
    @Test fun exactBorrowedTitleUsesVerifiedLibraryAndNeverCardId() {
        val url = libbyDownloadRecoveryUrl(ref, emptyList(), "bergen")
        assertEquals("https://libbyapp.com/library/bergen/everything/page-1/42", url)
        assertFalse(url!!.contains("private-card"))
        val book = Book(title = "Loan", sourceId = "no.deichman.libby", sourceBookId = "deichman:42", acquisitionUri = ref)
        assertEquals("https://libbyapp.com/library/deichman/everything/page-1/42", libbyDownloadRecoveryUrl(ref, listOf(book)))
    }
    @Test fun missingOrMismatchedScopeDoesNotGuessSelectedLibraryOrTitle() {
        assertNull(libbyDownloadRecoveryUrl(ref, emptyList()))
        assertNull(libbyDownloadRecoveryUrl(ref, listOf(Book(title = "Same title", sourceId = "no.deichman.libby", sourceBookId = "bergen:43", acquisitionUri = ref))))
        assertNull(libbyDownloadRecoveryUrl(ref, listOf(Book(title = "Loan", sourceId = "no.deichman.libby", sourceBookId = "loan:private-card:42", acquisitionUri = ref))))
        assertNull(libbyDownloadRecoveryUrl(ref, emptyList(), "../private-card"))
        assertNull(libbyDownloadRecoveryUrl("https://example.test/audio", emptyList(), "bergen"))
        val one = Book(title = "Loan", sourceId = "no.deichman.libby", sourceBookId = "bergen:42", acquisitionUri = ref)
        assertNull(libbyDownloadRecoveryUrl(ref, listOf(one, one.copy(sourceBookId = "deichman:42"))))

    }
    private fun webJob() = TransferJob(id = "job-one", title = "Loan", source = ref, kind = TransferKind.LIBBY,
        state = TransferStates.WAITING_LIBBY, libbyDownloadMethod = LibbyDownloadMethod.WEB, needsLibbyWebPreparation = true)
    private fun exactLoan() = LibbyLoan("42", "private-card", "Loan", "Author", null, libraryKey = "bergen", dueAtEpochMs = 2_000)

    @Test fun stagedOrCancelledJobCannotOpenBrowserOrRequestRefresh() {
        val request = webJob()
        listOf(null, request.copy(needsLibbyWebPreparation = false), request.copy(state = TransferStates.CANCELLED),
            request.copy(state = TransferStates.PUBLISHING), request.copy(state = TransferStates.READY),
            request.copy(state = TransferStates.PAUSED), request.copy(id = "other-job"),
            request.copy(source = LibbyReference.encode("other-card", "42")),
            request.copy(libbyDownloadMethod = LibbyDownloadMethod.NATIVE)).forEach { current ->
            assertFalse(isLiveLibbyWebRecovery(request, current))
            assertEquals(LibbyWebRecoveryDecision.Ignore, libbyWebRecoveryDecision(request, current, emptyList(), 1_000))
            assertEquals(LibbyWebRecoveryDecision.Ignore, libbyWebRecoveryDecision(request, current, listOf(exactLoan()), 1_000))
        }
        assertFalse(isLiveLibbyWebRecovery(request.copy(needsLibbyWebPreparation = false), request))
    }

    @Test fun missingExpiredOrUnscopedExactLoanUsesRefreshLoansForLiveJob() {
        val request = webJob()
        listOf(emptyList(), listOf(exactLoan().copy(cardId = "other-card")), listOf(exactLoan().copy(id = "43")),
            listOf(exactLoan().copy(dueAtEpochMs = 999)), listOf(exactLoan().copy(libraryKey = null)),
            listOf(exactLoan(), exactLoan().copy(accountId = "ambiguous-account"))).forEach { loans ->
            assertEquals(LibbyWebRecoveryDecision.RefreshLoans, libbyWebRecoveryDecision(request, request, loans, 1_000))
        }
    }

    @Test fun matchingExactLoanRoutesFreshLibraryScopeAndRetainsItsIdentity() {
        val request = webJob()
        val loan = exactLoan()
        val decision = libbyWebRecoveryDecision(request, request,
            listOf(loan.copy(cardId = "other-card", libraryKey = "deichman"), loan), 1_000)
        assertEquals(LibbyWebRecoveryDecision.Open(loan), decision)
        assertSame(loan, (decision as LibbyWebRecoveryDecision.Open).loan)
        val pausedRequest = request.copy(state = TransferStates.PAUSED)
        assertTrue(isLiveLibbyWebRecovery(pausedRequest, pausedRequest))
    }

}
