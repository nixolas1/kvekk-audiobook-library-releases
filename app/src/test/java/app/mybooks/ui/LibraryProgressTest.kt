package app.mybooks.ui

import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import org.junit.Assert.*
import org.junit.Test

class LibraryProgressTest {
    private fun book(id: String, position: Long = 30_000, finished: Boolean = false, played: Long = 1) = Book(id = id, title = id,
        positionMs = position, finished = finished, lastPlayedAt = played,
        tracks = listOf(AudioTrack("file:///$id.mp3", id, durationMs = 120_000)), durationMs = 120_000)
    @Test fun stripKeepsCurrentFirstExcludesFinishedUnstartedAndMissingAudioAndOrdersOtherProgress() {
        val books = listOf(book("current"), book("finished", finished = true), book("new", position = 0),
            book("saved").copy(tracks = emptyList()), book("older", played = 5), book("latest", played = 10))
        assertEquals(listOf("current", "latest", "older"), continueListening(books, "current").map { it.id })
        assertEquals(listOf("only"), continueListening(listOf(book("only")), "only").map { it.id })
        assertTrue(continueListening(emptyList(), null).isEmpty())
    }
    @Test fun unstartedCurrentBookStaysFirstAtZeroPositionWhileFinishedCurrentAndUnplayedOthersDropOut() {
        val current = book("current", position = 0)
        val finished = book("finished", position = 0, finished = true)
        val unstarted = book("unstarted", position = 0)
        val inProgress = book("progress", played = 5)
        val silent = book("silent").copy(tracks = emptyList())
        assertEquals(listOf("current", "progress"), continueListening(listOf(unstarted, inProgress, finished, current), "current").map { it.id })
        assertEquals(listOf("progress"), continueListening(listOf(unstarted, inProgress, finished, current), "finished").map { it.id })
        assertEquals(listOf("progress"), continueListening(listOf(unstarted, inProgress, silent), "silent").map { it.id })
        assertEquals(listOf("progress"), continueListening(listOf(unstarted, inProgress), null).map { it.id })
    }
    @Test fun progressUsesWholeBookAndUnknownPreviousTracksDoNotInventProgress() {
        val current = book("book").copy(trackIndex = 1, positionMs = 30_000,
            tracks = listOf(AudioTrack("file:///one", "one", durationMs = 60_000), AudioTrack("file:///two", "two", durationMs = 60_000)))
        assertEquals(.75f, libraryProgress(current)!!, .0001f)
        assertEquals("1 min left", libraryRemaining(current))
        assertEquals(1f, libraryProgress(current.copy(finished = true))!!, 0f)
        assertNull(libraryProgress(current.copy(tracks = current.tracks.mapIndexed { i, t -> if (i == 0) t.copy(durationMs = 0) else t })))
        assertNull(libraryProgress(book("unstarted", position = 0)))
    }
}
