package app.mybooks.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionChapterLabelTest {
    private val raw = listOf(
        AudioChapter("Book title_01", 0, 0, 10_000),
        AudioChapter("Book title_02", 0, 10_000, 20_000),
        AudioChapter("The ending", 1, 0, null),
    )

    @Test fun `embedded boundaries and backwards seeks use the current projected chapter`() {
        val chapters = ChapterNumbering().project(raw)
        assertEquals("Chapter 1", label(chapters, 0, 9_999))
        assertEquals("Chapter 2", label(chapters, 0, 10_000))
        assertEquals("Chapter 1", label(chapters, 0, 0))
        assertEquals("The ending", label(chapters, 1, 50_000))
    }

    @Test fun `saved intro numbering matches the phone chapter presentation`() {
        val chapters = ChapterNumbering(introCount = 1).project(raw)
        assertEquals("Intro 1", label(chapters, 0, 0))
        assertEquals("Chapter 1", label(chapters, 0, 10_000))
        assertEquals("Chapter 2", label(chapters, 1, 0))
    }

    @Test fun `missing chapter data uses meaningful track labels and never invents a lone chapter`() {
        assertEquals("Opening credits", sessionChapterLabel(emptyList(), 0, 0, "Book title", "Opening credits", 1))
        assertEquals("Track 2 of 3", sessionChapterLabel(emptyList(), 1, 0, "Book title", "Book title", 3))
        assertNull(sessionChapterLabel(emptyList(), 0, 0, "Book title", "Book title", 1))
        assertNull(sessionChapterLabel(listOf(AudioChapter("Book title", 0, 0, null)), 0, 0, "Book title", "Book title", 1))
    }

    private fun label(chapters: List<AudioChapter>, track: Int, position: Long) =
        sessionChapterLabel(chapters, track, position, "Book title", "Book title", 2)
}
