package app.mybooks.ui

import app.mybooks.data.Bookmark
import app.mybooks.playback.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarkRulesTest {
    private fun mark(id: String, track: Int, position: Long, created: Long = 0) =
        Bookmark(id = id, bookId = "b", title = id, trackIndex = track, positionMs = position, createdAt = created)

    @Test fun `bookmarks sort by file then position then creation`() {
        val sorted = bookmarkOrder(listOf(mark("c", 1, 5), mark("b", 0, 90, 2), mark("a", 0, 90, 1), mark("d", 0, 10)))
        assertEquals(listOf("d", "a", "b", "c"), sorted.map { it.id })
    }

    @Test fun `blank names fall back and long text is capped`() {
        assertEquals("Bookmark at 1:00", cleanBookmarkTitle("   ", "Bookmark at 1:00"))
        assertEquals("Hello", cleanBookmarkTitle("  Hello ", "x"))
        assertEquals(BOOKMARK_TITLE_MAX, cleanBookmarkTitle("a".repeat(500), "x").length)
        assertEquals(BOOKMARK_NOTE_MAX, cleanBookmarkNote("n".repeat(900)).length)
        assertEquals("", cleanBookmarkNote("  "))
    }

    @Test fun `only the playing book can be bookmarked`() {
        assertTrue(canBookmarkCurrent("b", "b", 0))
        assertFalse(canBookmarkCurrent("b", "other", 0))
        assertFalse(canBookmarkCurrent("b", null, -1))
        assertFalse(canBookmarkCurrent("b", "b", -1))
    }
    @Test fun `add captures position immediately and repeated tap reuses saved bookmark`() {
        val playing = PlaybackState(bookId = "b", trackIndex = 2, positionMs = 60_000)
        val captured = requireNotNull(capturedBookmark("b", playing, emptyList(), "Bookmark at 1:00"))
        assertEquals(2, captured.trackIndex)
        assertEquals(60_000L, captured.positionMs)
        val renamed = captured.copy(title = "Remember", note = "My note")
        assertEquals(renamed, capturedBookmark("b", playing, listOf(renamed), "Bookmark at 1:00"))
        assertEquals(captured.id, renamed.id)
        assertEquals(captured.positionMs, renamed.positionMs)
        assertEquals(captured.trackIndex, renamed.trackIndex)
        assertEquals(null, capturedBookmark("other", playing, emptyList(), "Wrong book"))
    }

}
