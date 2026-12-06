package app.mybooks.ui

import app.mybooks.data.hasAudio
import app.mybooks.data.Book
import app.mybooks.downloads.LibbyReference
import app.mybooks.downloads.TransferJob
import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.TransferStates
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.libby.LibbyLoan

internal data class LibbyLoanAcquisition(val book: Book?, val transfer: TransferJob?)

/** Durable library audio wins even when its completed transfer has been dismissed. */
internal fun libbyLoanAcquisition(loan: LibbyLoan, books: List<Book>, transfers: List<TransferJob>): LibbyLoanAcquisition {
    val reference = LibbyReference.encode(loan.cardId, loan.id)
    val matches = books.filter { book ->
        // A stored card reference is authoritative: do not borrow another card's transfer state.
        if (book.acquisitionUri?.startsWith("libby:") == true) book.acquisitionUri == reference
        else book.sourceId == "no.deichman.libby" && book.sourceBookId?.let {
            libbyLoanMatches(CatalogBook("no.deichman.libby", it, book.title, book.author), loan)
        } == true
    }
    val book = matches.firstOrNull { it.hasAudio } ?: matches.firstOrNull()
    val transfer = transfers.firstOrNull { it.kind == TransferKind.LIBBY && it.source == reference && it.state !in setOf(TransferStates.READY, TransferStates.CANCELLED) }
    return LibbyLoanAcquisition(book, transfer)
}
