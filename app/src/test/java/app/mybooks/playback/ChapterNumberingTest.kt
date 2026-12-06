package app.mybooks.playback

import org.junit.Assert.*
import org.junit.Test

class ChapterNumberingTest {
    private val raw = listOf(
        AudioChapter("Opening title", 0, 0, 14000),
        AudioChapter("Publisher", 0, 14000, 20000),
        AudioChapter("The journey", 0, 20000, 90000),
        AudioChapter("Arrival", 1, 0, 60000))

    @Test fun zeroPreservesOriginalAndTwoIntrosOnlyChangeTitles() {
        assertSame(raw, ChapterNumbering().project(raw))
        val numbered = ChapterNumbering(2).project(raw)
        assertEquals(listOf("Intro 1", "Intro 2", "Chapter 1", "Chapter 2"), numbered.map { it.title })
        assertEquals(raw, numbered.mapIndexed { i, c -> c.copy(title = raw[i].title) })
        assertEquals(ChapterNavigation.indexAt(raw, 0, 23000), ChapterNavigation.indexAt(numbered, 0, 23000))
        assertEquals(ChapterNavigation.nextTarget(raw, 0, 23000), ChapterNavigation.nextTarget(numbered, 0, 23000))
        assertSame(raw, ChapterNumbering(0).project(raw))
        assertEquals("—", ChapterNumbering(2).gutter(0))
        assertEquals("1", ChapterNumbering(2).gutter(2))
    }

    @Test fun boundsLeaveOneChapterAndHandleEmptyOrNegative() {
        assertEquals(listOf("Intro 1", "Intro 2", "Intro 3", "Chapter 1"), ChapterNumbering(999).project(raw).map { it.title })
        assertEquals(0, ChapterNumbering(-1).bounded(4).introCount)
        assertEquals(0, ChapterNumbering(5).bounded(0).introCount)
        assertTrue(ChapterNumbering(5).project(emptyList()).isEmpty())
        assertEquals("Opening title", ChapterNumbering(5).project(raw.take(1)).single().title)
    }

    @Test fun projectionCachesTicksButInvalidatesBookAndConfiguration() {
        val cache = ChapterNumberingProjection()
        val projected = cache.project("a", raw, ChapterNumbering(2))
        assertSame(projected, cache.project("a", raw, ChapterNumbering(2)))
        assertNotSame(projected, cache.project("b", raw, ChapterNumbering(2)))
        assertSame(raw, cache.project("b", raw, ChapterNumbering()))
    }
    @Test fun numericAndRepeatedFilenameTitlesAreReadableWithoutChangingBoundaries() {
        val numeric = raw.mapIndexed { i, chapter -> chapter.copy(title = "%03d".format(i + 1)) }
        val display = ChapterNumbering().project(numeric)
        assertEquals(listOf("Chapter 1", "Chapter 2", "Chapter 3", "Chapter 4"), display.map { it.title })
        assertEquals(numeric, display.mapIndexed { i, chapter -> chapter.copy(title = numeric[i].title) })
        val repetitive = numeric.mapIndexed { i, chapter -> chapter.copy(title = "Worth the Candle Through Adversity Book 1 - %02d".format(i + 1)) }
        assertEquals(display.map { it.title }, ChapterNumbering().project(repetitive).map { it.title })
        assertEquals("001", numeric.first().title)
        assertEquals("Intro 1", ChapterNumbering(1).project(repetitive).first().title)
    }

    @Test fun meaningfulNumbersAndMixedChapterNamesStayIntact() {
        val meaningful = raw.mapIndexed { i, chapter -> chapter.copy(title = listOf("1984: A beginning", "Part 1 - 01", "Arrival - 02", "Chapter 003: Home")[i]) }
        assertSame(meaningful, ChapterNumbering().project(meaningful))
    }

    @Test fun namedOpenersAndEndingsDoNotPreventRepeatedStemCleanup() {
        val chapters = raw.mapIndexed { i, chapter -> chapter.copy(title = listOf(
            "Opening credits", "Long Book Title 001", "Long Book Title -02", "Epilogue: Twenty years later"
        )[i]) }
        assertEquals(listOf("Opening credits", "Chapter 1", "Chapter 2", "Epilogue: Twenty years later"),
            ChapterNumbering().project(chapters).map { it.title })
    }

    @Test fun zeroSourceIndexAndMeaningfulNumberedSubtitlesStayTruthful() {
        val chapters = raw.mapIndexed { i, chapter -> chapter.copy(title = listOf(
            "000", "Chapter 1: The year 1984", "A different title 02", "A third title - 03"
        )[i]) }
        assertEquals(listOf("Chapter 0", "Chapter 1: The year 1984", "A different title 02", "A third title - 03"),
            ChapterNumbering().project(chapters).map { it.title })
    }

    @Test fun structuralLabelsRemainMeaningful() {
        val chapters = raw.mapIndexed { i, chapter -> chapter.copy(title = "Part ${i + 1}") }
        assertSame(chapters, ChapterNumbering().project(chapters))
    }

    @Test fun repeatedPartFilenamesLoseBookStemAndCopySuffixOnlyInDisplay() {
        val chapters = (1..6).map { number -> AudioChapter(
            "The World Without Us-Part%02d".format(number) + if (number == 6) "~2" else "", number - 1, 0, 60000
        ) }
        val projected = ChapterNumbering().project(chapters)
        assertEquals((1..6).map { "Part $it" }, projected.map { it.title })
        assertEquals(chapters, projected.mapIndexed { index, chapter -> chapter.copy(title = chapters[index].title) })
        assertEquals("The World Without Us-Part06~2", chapters.last().title)
    }

    @Test fun duplicatePartsStayDistinctAndMeaningfulSubtitlesRemain() {
        val chapters = raw.mapIndexed { index, chapter -> chapter.copy(title = listOf(
            "The World Without Us-Part01", "The World Without Us-Part01~2",
            "Part 2: The return", "The World Without Us-Part03: A lasting mark"
        )[index]) }
        assertEquals(listOf("Part 1", "Part 1 (2)", "Part 2: The return", "The World Without Us-Part03: A lasting mark"),
            ChapterNumbering().project(chapters).map { it.title })
        val unique = listOf(AudioChapter("A meaningful book-Part01", 0, 0, 60000))
        assertSame(unique, ChapterNumbering().project(unique))
    }

}
