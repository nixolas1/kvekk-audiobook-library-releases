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
}
