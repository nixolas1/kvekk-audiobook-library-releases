package app.mybooks.ui

import app.mybooks.data.Book
import app.mybooks.playback.BookPreviewState
import app.mybooks.playback.PlaybackState
import org.junit.Assert.*
import org.junit.Test

class MiniPlayerCaptionTest {
    private val book = Book(id = "finished", title = "Finished recording", finished = true)
    private val terminal = PlaybackState(bookId = book.id, ended = true, positionMs = 3_999, durationMs = 4_000)

    @Test fun terminalCaptionUsesCompletionRatherThanRoundedRemainingTime() {
        assertTrue(miniPlayerShowsFinished(terminal, book))
        assertFalse(miniPlayerShowsFinished(terminal, book.copy(finished = false)))
        assertFalse(miniPlayerShowsFinished(terminal, book.copy(id = "other")))
    }

    @Test fun activeReplayAndManualFinishedMidpositionKeepTimeCaption() {
        assertFalse(miniPlayerShowsFinished(terminal.copy(playing = true), book))
        assertFalse(miniPlayerShowsFinished(terminal.copy(loading = true), book))
        assertFalse(miniPlayerShowsFinished(terminal.copy(ended = false, positionMs = 2_000), book))
        assertFalse(miniPlayerShowsFinished(terminal.copy(error = "Unavailable"), book))
    }

    @Test fun sampleMiniPlayerCaptionAvoidsRepeatingSampleWhenDurationUnknown() {
        assertEquals(
            "A. Writer · 2:03",
            sampleMiniPlayerCaption(BookPreviewState(recordingKey = "k", playing = true, author = "A. Writer", durationMs = 123_000)),
        )
        assertEquals(
            "A. Writer · Loading…",
            sampleMiniPlayerCaption(BookPreviewState(recordingKey = "k", loading = true, author = "A. Writer", durationMs = 0)),
        )
        assertEquals(
            "Loading…",
            sampleMiniPlayerCaption(BookPreviewState(recordingKey = "k", loading = true, author = "", durationMs = 0)),
        )
        assertEquals(
            "A. Writer",
            sampleMiniPlayerCaption(BookPreviewState(recordingKey = "k", playing = true, author = "A. Writer", durationMs = 0)),
        )
        assertEquals(
            "",
            sampleMiniPlayerCaption(BookPreviewState(recordingKey = "k", playing = true, author = "", durationMs = 0)),
        )
    }
}
