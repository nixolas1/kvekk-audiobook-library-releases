package app.mybooks.ui

import app.mybooks.data.Book
import app.mybooks.downloads.LibbyReference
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
    @Test fun twoCardsUseTheSamePublicTitlePageWithoutExposingTheirLoanIdentity() {
        val first = libbyDownloadRecoveryUrl(LibbyReference.encode("private-card-one", "42"), emptyList(), "bergen")
        val second = libbyDownloadRecoveryUrl(LibbyReference.encode("private-card-two", "42"), emptyList(), "bergen")
        assertEquals(first, second)
        assertEquals("https://libbyapp.com/library/bergen/everything/page-1/42", first)
        assertFalse(first!!.contains("private-card"))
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
}
