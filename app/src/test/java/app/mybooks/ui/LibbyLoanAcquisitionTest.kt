package app.mybooks.ui

import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.hasAudio
import app.mybooks.downloads.LibbyReference
import app.mybooks.downloads.TransferJob
import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.TransferStates
import app.mybooks.sources.libby.LibbyCard
import app.mybooks.sources.libby.LibbyLoan
import org.junit.Assert.*
import org.junit.Test

class LibbyLoanAcquisitionTest {
    private val loan = LibbyLoan("42", "card-a", "Don't Trust Fish", "Author", null, libraryKey = "deichman")
    private val reference = LibbyReference.encode("card-a", "42")
    private val saved = Book(title = loan.title, sourceId = "no.deichman.libby", sourceBookId = "deichman:42",
        acquisitionUri = reference, tracks = listOf(AudioTrack("content://audio/book.m4b", "Audio")))
    private fun job(state: String = TransferStates.DOWNLOADING, source: String = reference) =
        TransferJob("job", loan.title, source, TransferKind.LIBBY, state)

    @Test fun persistedAudioWorksWithoutCompletedTransferRecord() {
        assertEquals(saved, libbyLoanAcquisition(loan, listOf(saved), emptyList()).book)
    }
    @Test fun catalogueAndLegacyLoanIdentitiesFindSavedAudio() {
        for (identity in listOf("deichman:42", "42", "loan:card-a:42")) {
            val book = saved.copy(sourceBookId = identity, acquisitionUri = null)
            assertEquals(book, libbyLoanAcquisition(loan, listOf(book), emptyList()).book)
        }
    }
    @Test fun differentCardAndDifferentLibraryDoNotClaimAudio() {
        assertNull(libbyLoanAcquisition(loan, listOf(saved.copy(acquisitionUri = LibbyReference.encode("card-b", "42"))), emptyList()).book)
        assertNull(libbyLoanAcquisition(loan, listOf(saved.copy(acquisitionUri = null, sourceBookId = "bergen:42")), emptyList()).book)
    }
    @Test fun activeAndRecoverableTransfersRouteToExistingDownload() {
        for (state in listOf(TransferStates.DOWNLOADING, TransferStates.WAITING_LIBBY, TransferStates.PAUSED, TransferStates.FAILED, TransferStates.NEEDS_STORAGE)) {
            assertEquals(state, libbyLoanAcquisition(loan, emptyList(), listOf(job(state))).transfer?.state)
        }
    }
    @Test fun finishedOrOtherCardJobsDoNotPreventFreshDownload() {
        for (job in listOf(job(TransferStates.READY), job(TransferStates.CANCELLED), job(source = LibbyReference.encode("card-b", "42")))) {
            assertNull(libbyLoanAcquisition(loan, emptyList(), listOf(job)).transfer)
        }
    }
    @Test fun removedOrMissingAudioDoesNotClaimPlayability() {
        for (tracks in listOf(emptyList(), listOf(AudioTrack("missing:content://old/audio", "Audio")))) {
            assertFalse(libbyLoanAcquisition(loan, listOf(saved.copy(tracks = tracks)), emptyList()).book!!.hasAudio)
        }
    }
    @Test fun playableDuplicateWinsOverSavedMetadataOnlyRecord() {
        assertEquals(saved, libbyLoanAcquisition(loan, listOf(saved.copy(tracks = emptyList()), saved), emptyList()).book)
    }
    @Test fun duplicateCardsInSameLibraryScopeAudioAndTransfersSeparately() {
        val secondCardLoan = loan.copy(cardId = "card-b", cardName = "Partner Card")
        val transferOnSecondCard = job(TransferStates.DOWNLOADING, source = LibbyReference.encode("card-b", "42"))
        val firstResult = libbyLoanAcquisition(loan, listOf(saved), listOf(transferOnSecondCard))
        val secondResult = libbyLoanAcquisition(secondCardLoan, listOf(saved), listOf(transferOnSecondCard))
        assertEquals(saved, firstResult.book)
        assertNull(firstResult.transfer)
        assertNull(secondResult.book)
        assertEquals(transferOnSecondCard, secondResult.transfer)
    }
    @Test fun sameTitleAcrossDifferentLibrariesDoesNotShareLegacySavedAudio() {
        val legacySaved = saved.copy(acquisitionUri = null, sourceBookId = "deichman:42")
        val bergenLoan = loan.copy(cardId = "card-b", libraryKey = "bergen", libraryName = "Bergen Public Library")
        assertEquals(legacySaved, libbyLoanAcquisition(loan, listOf(legacySaved), emptyList()).book)
        assertNull(libbyLoanAcquisition(bergenLoan, listOf(legacySaved), emptyList()).book)
    }
    @Test fun duplicateCardAttributionDisambiguatesNamedAndUnnamedCards() {
        val firstCard = LibbyCard("card-a", "Personal", "deichman", "Deichman", "1")
        val secondCard = LibbyCard("card-b", "", "deichman", "Deichman", "1")
        val firstLoan = loan.copy(libraryName = "Deichman", cardName = "Personal")
        val secondLoan = loan.copy(cardId = "card-b", libraryName = "Deichman", cardName = null)
        val allLoans = listOf(firstLoan, secondLoan)
        val cards = listOf(firstCard, secondCard)
        assertEquals("Deichman · Personal", libbyLoanAttribution(firstLoan, allLoans, cards).subtitle())
        assertEquals("Deichman · Card …rd-b", libbyLoanAttribution(secondLoan, allLoans, cards).subtitle())
    }
}
