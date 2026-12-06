package app.mybooks.playback

import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import org.junit.Assert.*
import org.junit.Test

class DrivingCatalogTest {
    private fun book(id: String = "book", uri: String = "content://books/chapter", played: Long = 0) =
        Book(id = id, title = "The Culture", author = "Iain Banks", series = "Culture", lastPlayedAt = played,
            tracks = listOf(AudioTrack(uri, "Chapter 1")))

    @Test fun onlyCompleteLocalUnprotectedBooksAreEligible() {
        assertTrue(drivingBookEligible(book()))
        assertTrue(drivingBookEligible(book(uri = "file:///storage/book.m4b")))
        assertTrue(drivingBookEligible(book(uri = "/storage/book.m4b")))
        listOf("https://example.com/book.mp3", "audible-offline:book", "", "content:/missing-authority", "file://remote/book").forEach {
            assertFalse(it, drivingBookEligible(book(uri = it)))
        }
        assertFalse(drivingBookEligible(book().copy(tracks = emptyList())))
        assertFalse(drivingBookEligible(book().copy(tracks = listOf(AudioTrack("content://books/1", "Protected", offlinePackage = true)))))
        assertFalse(drivingBookEligible(book().copy(tracks = book().tracks + AudioTrack("https://example.com/2", "Missing chapter"))))
    }

    @Test fun inaccessibleTracksAreExcludedAndResumeNeverRestartsFinishedBooks() {
        val catalog = DrivingCatalog(listOf(book("old", played = 10), book("new", played = 20), book("done", played = 30).copy(finished = true)))
        assertEquals("new", catalog.resumeBook()?.id)
        assertEquals("old", catalog.playableBook(DrivingCatalog.mediaId("old"))?.id)
        assertNull(catalog.playableBook("old"))
        assertNull(DrivingCatalog(listOf(book()), canReadTrack = { false }).playableBook(DrivingCatalog.mediaId("book")))
        assertNull(DrivingCatalog(listOf(book())).resumeBook())
    }

    @Test fun paginationRejectsInvalidValuesAndCannotOverflow() {
        assertEquals(listOf(3, 4), drivingPage(listOf(1, 2, 3, 4, 5), 1, 2))
        assertEquals(listOf(5), drivingPage(listOf(1, 2, 3, 4, 5), 2, 2))
        assertTrue(drivingPage(listOf(1), Int.MAX_VALUE, Int.MAX_VALUE).isEmpty())
        assertTrue(drivingPage(listOf(1), -1, 1).isEmpty())
        assertTrue(drivingPage(listOf(1), 0, 0).isEmpty())
    }

    @Test fun searchUsesTitleAuthorSeriesAndPrioritizesActiveListening() {
        val waiting = book("waiting").copy(title = "Other", series = "Culture")
        val active = book("active", played = 50)
        assertEquals(listOf("active", "waiting"), drivingSearch(listOf(waiting, active), " CULTURE banks ").map { it.id })
        assertTrue(drivingSearch(listOf(active), "no match").isEmpty())
        assertTrue(drivingSearch(listOf(active), "  ").isEmpty())
        assertEquals("driving:book:colon:and/slash", DrivingCatalog.mediaId("colon:and/slash"))
    }

    @Test fun exactVoiceTitlePrecedesAnActivePartialTitle() {
        val exact = book("exact").copy(title = "Culture")
        val partial = book("partial", played = 100).copy(title = "The Culture")
        assertEquals(listOf("exact", "partial"), drivingSearch(listOf(partial, exact), "Culture").map { it.id })
    }

    @Test fun completionUsesEveryChapterAndDoesNotGuessUnknownLengths() {
        val sample = book().copy(tracks = listOf(AudioTrack("content://books/1", "One", 100),
            AudioTrack("content://books/2", "Two", 300)), trackIndex = 1, positionMs = 100)
        assertEquals(0.5, drivingCompletionFraction(sample)!!, 0.0001)
        assertEquals(1, drivingCompletionStatus(sample))
        assertEquals(0, drivingCompletionStatus(book()))
        assertEquals(2, drivingCompletionStatus(sample.copy(finished = true)))
        assertNull(drivingCompletionFraction(book()))
        assertEquals(1.0, drivingCompletionFraction(book().copy(finished = true))!!, 0.0)
    }

    @Test fun continueSubtitleUsesSavedWholeBookPositionAndOmitsUnknownProgress() {
        val sample = book(played = 10).copy(tracks = listOf(AudioTrack("content://books/1", "One", 100),
            AudioTrack("content://books/2", "Two", 300)), trackIndex = 1, positionMs = 100)
        assertEquals("Iain Banks · 50% listened", drivingContinueSubtitle(sample))
        assertEquals("50% listened", drivingContinueSubtitle(sample.copy(author = "")))
        assertEquals("50% listened", drivingContinueSubtitle(sample.copy(author = "Unknown author")))
        assertEquals("Iain Banks", drivingContinueSubtitle(book(played = 10)))
        assertEquals("Iain Banks", drivingContinueSubtitle(sample.copy(lastPlayedAt = 0)))
        assertEquals("Iain Banks", drivingContinueSubtitle(sample.copy(finished = true)))
        val threePercent = book(played = 10).copy(tracks = listOf(AudioTrack("content://books/1", "One", 1000)), positionMs = 39)
        assertEquals("Iain Banks · 3% listened", drivingContinueSubtitle(threePercent))
    }

    @Test fun singleFileMayUseMeasuredWholeBookDurationButMissingMultiFileLengthsStayUnknown() {
        val imported = book(played = 10).copy(durationMs = 1000, positionMs = 39)
        assertEquals("Iain Banks · 3% listened", drivingContinueSubtitle(imported))
        assertNull(drivingCompletionFraction(imported.copy(durationMs = 0)))
        assertNull(drivingCompletionFraction(imported.copy(trackIndex = 1)))
        assertNull(drivingCompletionFraction(imported.copy(tracks = imported.tracks + AudioTrack("content://books/2", "Two", 500))))
        assertEquals(0.5, drivingCompletionFraction(imported.copy(tracks = listOf(AudioTrack("content://books/1", "One", 2000)), positionMs = 1000))!!, 0.0)
    }
}
