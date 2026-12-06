package app.mybooks.playback

import org.junit.Assert.*
import org.junit.Test

class ChapterBuilderTest {
    private fun raw(title: String?, start: Long, end: Long? = null) = RawChapter(title, start, end)

    @Test fun parsesSecondsAndRejectsGarbage() {
        assertEquals(12_345L, ChapterBuilder.parseSeconds("12.345"))
        assertEquals(0L, ChapterBuilder.parseSeconds(" 0.000000 "))
        assertEquals(1_000L, ChapterBuilder.parseSeconds("1"))
        assertNull(ChapterBuilder.parseSeconds(null)); assertNull(ChapterBuilder.parseSeconds(""))
        assertNull(ChapterBuilder.parseSeconds("abc")); assertNull(ChapterBuilder.parseSeconds("NaN")); assertNull(ChapterBuilder.parseSeconds("Infinity"))
        assertNull(ChapterBuilder.parseSeconds("1e12"))
        assertEquals(2_500L, ChapterBuilder.ticksToMs(2500, "1/1000")); assertEquals(1_500L, ChapterBuilder.ticksToMs(3, "1/2"))
        assertNull(ChapterBuilder.ticksToMs(5, "bogus")); assertNull(ChapterBuilder.ticksToMs(5, "0/0")); assertNull(ChapterBuilder.ticksToMs(null, "1/1000"))
    }

    @Test fun ffprobeFieldsPreferTimesThenTicks() {
        assertEquals(RawChapter("A", 1_000, 2_000), RawChapter.fromFfprobe("1.0", "2.0", 99, 99, "1/1000", "A"))
        assertEquals(RawChapter("B", 3_000, 4_000), RawChapter.fromFfprobe(null, "n/a", 3000, 4000, "1/1000", "B"))
        assertEquals(RawChapter(null, 3_000, null), RawChapter.fromFfprobe("3", null, null, null, null, null))
        assertNull(RawChapter.fromFfprobe("bad", null, null, null, null, "x"))
    }

    @Test fun titlesAreCleanedAndBounded() {
        assertEquals("Chapter One", ChapterBuilder.cleanTitle("  Chapter \n\t One\u0000 "))
        assertEquals("", ChapterBuilder.cleanTitle("  \u0000  ")); assertEquals("", ChapterBuilder.cleanTitle(null))
        val long = ChapterBuilder.cleanTitle("x".repeat(500)); assertEquals(ChapterBuilder.MAX_TITLE_LENGTH, long.length)
        val emoji = ChapterBuilder.cleanTitle("a".repeat(199) + "😀"); assertFalse(emoji.last().isHighSurrogate())
        assertEquals("Chapter 1", ChapterBuilder.fileTitle("Chapter 1.mp3")); assertEquals("a.b", ChapterBuilder.fileTitle("a.b.m4b"))
        assertEquals("no extension", ChapterBuilder.fileTitle("no extension")); assertEquals("1. Intro", ChapterBuilder.fileTitle("1. Intro"))
        assertEquals("", ChapterBuilder.fileTitle(""))
    }

    @Test fun noMetadataFramesTheFileAsOneChapter() {
        assertEquals(listOf(AudioChapter("Part 1", 3, 0, 60_000)), ChapterBuilder.forFile(3, "Part 1.mp3", 60_000, emptyList()))
        val unknown = ChapterBuilder.forFile(0, "x.mp3", null, emptyList()).single()
        assertNull(unknown.endMs); assertNull(unknown.durationMs)
        assertNull(ChapterBuilder.forFile(0, "x.mp3", 0, emptyList()).single().endMs)
    }

    @Test fun embeddedChaptersCoverWholeFileFromZero() {
        val result = ChapterBuilder.forFile(0, "book.m4b", 100_000, listOf(raw("One", 5_000, 40_000), raw("Two", 40_000, 70_000)))
        assertEquals(listOf(AudioChapter("One", 0, 0, 40_000), AudioChapter("Two", 0, 40_000, 100_000)), result)
        assertEquals(40_000L, result[0].durationMs); assertEquals(60_000L, result[1].durationMs)
    }

    @Test fun sortsDedupesAndClampsToDuration() {
        val result = ChapterBuilder.forFile(0, "b.m4b", 90_000, listOf(
            raw("Three", 60_000), raw("Two", 30_000), raw("", 30_000), raw("One", -5_000), raw("Past end", 90_000), raw("Way past", 200_000)))
        assertEquals(listOf("One", "Two", "Three"), result.map { it.title })
        assertEquals(listOf(0L, 30_000L, 60_000L), result.map { it.startMs })
        assertEquals(listOf<Long?>(30_000, 60_000, 90_000), result.map { it.endMs })
    }

    @Test fun duplicateStartKeepsTheFirstUnlessItsTitleIsBlank() {
        assertEquals("First", ChapterBuilder.forFile(0, "b.m4b", 10_000, listOf(raw("First", 0), raw("Second", 0), raw("Late", 5_000))).first().title)
        assertEquals("Named", ChapterBuilder.forFile(0, "b.m4b", 10_000, listOf(raw(null, 0), raw("Named", 0), raw("Late", 5_000))).first().title)
    }

    @Test fun unknownDurationLeavesLastEndUnknownUnlessChapterSaysOtherwise() {
        assertNull(ChapterBuilder.forFile(0, "b.m4b", null, listOf(raw("A", 0, 10), raw("B", 10))).last().endMs)
        assertEquals(50_000L, ChapterBuilder.forFile(0, "b.m4b", null, listOf(raw("A", 0, 10_000), raw("B", 10_000, 50_000))).last().endMs)
        assertNull(ChapterBuilder.forFile(0, "b.m4b", null, listOf(raw("A", 0), raw("B", 10_000, 5_000))).last().endMs)
    }

    @Test fun singleUntitledChapterUsesFileNameAndOthersAreNumbered() {
        assertEquals("Story", ChapterBuilder.forFile(0, "Story.m4b", 10_000, listOf(raw(" ", 2_000))).single().title)
        val chapters = ChapterBuilder.assemble(
            ChapterBuilder.forFile(1, "b.mp3", 10_000, listOf(raw("", 0), raw("Named", 5_000))) + ChapterBuilder.forFile(0, "a.mp3", 4_000, listOf(raw(null, 0), raw(null, 2_000))))
        assertEquals(listOf("Chapter 1", "Chapter 2", "Chapter 3", "Named"), chapters.map { it.title })
        assertEquals(listOf(0, 0, 1, 1), chapters.map { it.trackIndex })
    }

    @Test fun chapterCountIsBounded() {
        val many = (0 until ChapterBuilder.MAX_CHAPTERS_PER_FILE + 100).map { raw("c$it", it * 10L) }
        assertEquals(ChapterBuilder.MAX_CHAPTERS_PER_FILE, ChapterBuilder.forFile(0, "x", null, many).size)
    }

    // --- navigation over a book: file 0 has two chapters (0-60s,60-100s), file 1 has none embedded (0-50s), file 2 one chapter with unknown end
    private val book = listOf(AudioChapter("A", 0, 0, 60_000), AudioChapter("B", 0, 60_000, 100_000), AudioChapter("C", 1, 0, 50_000), AudioChapter("D", 2, 0, null))

    @Test fun currentChapterFollowsPositionAcrossBoundariesAndFiles() {
        assertEquals(0, ChapterNavigation.indexAt(book, 0, 0)); assertEquals(0, ChapterNavigation.indexAt(book, 0, 59_999))
        assertEquals(1, ChapterNavigation.indexAt(book, 0, 60_000)); assertEquals(1, ChapterNavigation.indexAt(book, 0, 500_000))
        assertEquals(2, ChapterNavigation.indexAt(book, 1, 10)); assertEquals(3, ChapterNavigation.indexAt(book, 2, 123_456))
        assertEquals(-1, ChapterNavigation.indexAt(book, 5, 0)); assertEquals(-1, ChapterNavigation.indexAt(emptyList(), 0, 0))
    }

    @Test fun previousRestartsAfterThreeSecondsElseGoesBack() {
        assertEquals(1, ChapterNavigation.previousTarget(book, 0, 63_000))
        assertEquals(0, ChapterNavigation.previousTarget(book, 0, 62_999))
        assertEquals(0, ChapterNavigation.previousTarget(book, 0, 1_000)) // first chapter: restart
        assertEquals(1, ChapterNavigation.previousTarget(book, 1, 1_000)) // crosses back into the previous file
        assertEquals(2, ChapterNavigation.previousTarget(book, 1, 3_000)) // exactly 3 s restarts
        assertEquals(-1, ChapterNavigation.previousTarget(emptyList(), 0, 0))
    }

    @Test fun nextStopsAtTheLastChapter() {
        assertEquals(1, ChapterNavigation.nextTarget(book, 0, 0)); assertEquals(2, ChapterNavigation.nextTarget(book, 0, 70_000))
        assertEquals(3, ChapterNavigation.nextTarget(book, 1, 49_000)); assertEquals(-1, ChapterNavigation.nextTarget(book, 2, 0))
        assertEquals(-1, ChapterNavigation.nextTarget(emptyList(), 0, 0))
    }

    @Test fun playerDurationFillsOnlyAnUnknownEndOfThatFile() {
        val filled = ChapterNavigation.withKnownEnd(book, 2, 80_000)
        assertEquals(80_000L, filled[3].endMs); assertEquals(book.take(3), filled.take(3))
        assertSame(book, ChapterNavigation.withKnownEnd(book, 0, 80_000)) // already known
        assertSame(book, ChapterNavigation.withKnownEnd(book, 2, 0)); assertSame(book, ChapterNavigation.withKnownEnd(book, 2, -9_223_372_036_854_775_807L))
        assertNull(book[3].endMs)
    }
}
