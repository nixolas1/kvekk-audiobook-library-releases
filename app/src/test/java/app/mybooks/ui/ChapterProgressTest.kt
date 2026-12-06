package app.mybooks.ui

import app.mybooks.playback.AudioChapter
import org.junit.Assert.*
import org.junit.Test

class ChapterProgressTest {
    @Test fun scrubberSeeksUseChapterOffsetsAndClampToTheVisibleRange() {
        val chapter = ChapterView(2, 4, "Third chapter", 60_000, 90_000, 5_000)
        assertEquals(72_000L, scrubberSeekPosition(12_000, chapter, 30_000))
        assertEquals(60_000L, scrubberSeekPosition(-1, chapter, 30_000))
        assertEquals(90_000L, scrubberSeekPosition(40_000, chapter, 30_000))
        assertEquals(12_000L, scrubberSeekPosition(12_000, null, 90_000))
        assertEquals(0L, scrubberSeekPosition(12_000, null, 0))
    }

    private val m4b = listOf(AudioChapter("Opening", 0, 0, 60_000), AudioChapter("", 0, 60_000, 180_000), AudioChapter("End", 0, 180_000, null))

    @Test fun currentChapterIsRelativeToItsStart() {
        val v = currentChapter(m4b, 1, 0, 90_000, 300_000)!!
        assertEquals(30_000L, v.elapsedMs); assertEquals(120_000L, v.durationMs); assertEquals(90_000L, v.remainingMs)
        assertEquals("Chapter 2", v.title)
    }

    @Test fun lastChapterWithoutEndUsesFileLength() {
        assertEquals(120_000L, currentChapter(m4b, 2, 0, 200_000, 300_000)!!.durationMs)
        assertNull(currentChapter(m4b, 2, 0, 200_000, 0)!!.durationMs)
    }

    @Test fun mismatchedChapterFallsBackToWholeFile() {
        assertNull(currentChapter(m4b, 5, 0, 10, 300_000))
        assertNull(currentChapter(m4b, 0, 1, 10, 300_000))
        assertNull(currentChapter(m4b, 0, 0, 120_000, 300_000))
    }

    @Test fun previousRestartsPastThresholdThenGoesBack() {
        assertEquals(1, previousChapterTarget(currentChapter(m4b, 1, 0, 70_000, 300_000)!!.copy(elapsedMs = 10_000)))
        assertEquals(1, previousChapterTarget(currentChapter(m4b, 1, 0, 100_000, 300_000)!!))
        assertNull(previousChapterTarget(currentChapter(m4b, 0, 0, 1_000, 300_000)!!))
        assertEquals(0, previousChapterTarget(currentChapter(m4b, 0, 0, 10_000, 300_000)!!))
        assertFalse(hasNextChapter(currentChapter(m4b, 2, 0, 200_000, 300_000)!!))
    }

    @Test fun multiFileBookClockNeedsEveryLength() {
        val ch = listOf(AudioChapter("A", 0, 0, 100), AudioChapter("B", 1, 0, 200), AudioChapter("C", 2, 0, null))
        val unknownLast = fileLengths(ch, listOf(0, 0, 0), 1, 0)
        assertEquals(listOf(100L, 200L, null), unknownLast)
        assertEquals(BookClock(150L, null), bookClock(unknownLast, 1, 50))
        val known = fileLengths(ch, listOf(0, 0, 0), 2, 400)
        assertEquals(BookClock(350L, 700L), bookClock(known, 2, 50))
        assertEquals(BookClock(null, null), bookClock(emptyList(), 0, 5))
    }

    @Test fun sparseEndsDoNotCrashAndThresholdMatchesPlayback() {
        assertEquals(listOf(200L), fileLengths(listOf(AudioChapter("A", 0, 0, null), AudioChapter("B", 0, 100, 200)), listOf(0), -1, 0))
        assertEquals(1, previousChapterTarget(ChapterView(1, 3, "B", 100, 5000, 3000)))
        assertEquals("", chapterTitle(m4b, -1))
    }

    @Test fun rowsCarryBookStartWhenKnown() {
        val ch = listOf(AudioChapter("A", 0, 0, 100), AudioChapter("B", 1, 0, null))
        val rows = chapterRows(ch, listOf(100L, 250L))
        assertEquals(100L, rows[1].bookStartMs); assertEquals(250L, rows[1].durationMs)
        assertNull(chapterRows(ch, listOf(null, 250L))[1].bookStartMs)
    }
}
