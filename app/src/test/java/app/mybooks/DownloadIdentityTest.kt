package app.mybooks

import app.mybooks.data.Book
import app.mybooks.data.matchingDownloadBook
import org.junit.Assert.*
import org.junit.Test

class DownloadIdentityTest {
    private val magnet = "magnet:?xt=urn:btih:" + "a".repeat(40)
    private val saved = Book(id = "saved", title = "Some Book", author = "Known Author", acquisitionUri = "$magnet&tr=udp://old.example:1337/announce", acquisitionKind = "TORRENT", finished = true, positionMs = 123)

    @Test fun trackerChangesAndCloudDownloaderKeepSavedBook() {
        assertEquals(saved, matchingDownloadBook(listOf(saved), "new-job", "  Some  Book  ", "$magnet&tr=udp://new.example:1337/announce", "TORBOX"))
    }

    @Test fun jobIdentityTakesPriorityOverAnotherBookWithTheSameUrl() {
        val sameUrl = saved.copy(id = "another", acquisitionUri = magnet)
        val linked = saved.copy(acquisitionId = "job")
        assertEquals(linked, matchingDownloadBook(listOf(sameUrl, linked), "job", saved.title, magnet, "TORRENT"))
    }

    @Test fun hashAloneDoesNotMergeDifferentBooksInASeriesTorrent() {
        assertNull(matchingDownloadBook(listOf(saved), "job", "Another Book", magnet, "TORRENT"))
        assertNull(matchingDownloadBook(listOf(saved), "job", saved.title, "magnet:?xt=urn:btih:" + "b".repeat(40), "TORRENT"))
    }

    @Test fun invalidHashesAndOtherTransferKindsDoNotMatch() {
        assertNull(matchingDownloadBook(listOf(saved), "job", saved.title, "magnet:?xt=invalid", "TORRENT"))
        assertNull(matchingDownloadBook(listOf(saved), "job", saved.title, magnet, "HTTP"))
    }

    @Test fun ambiguousSavedReleasesAreNotOverwritten() {
        assertNull(matchingDownloadBook(listOf(saved, saved.copy(id = "second")), "job", saved.title, magnet, "TORRENT"))
    }

    @Test fun exactHttpReferenceStillMatches() {
        val http = saved.copy(acquisitionKind = "HTTP", acquisitionUri = "https://example.com/audio.m4b")
        assertEquals(http, matchingDownloadBook(listOf(http), "job", http.title, http.acquisitionUri!!, "HTTP"))
    }
}
