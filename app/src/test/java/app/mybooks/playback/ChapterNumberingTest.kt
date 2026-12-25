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

    @Test fun leadingNumberWithRepeatedSuffixNormalizesToChapters() {
        val chapters = (1..10).map { number ->
            AudioChapter("%02d - This Is How You Lose the Time War".format(number), number - 1, 0, 60_000)
        }
        val projected = ChapterNumbering().project(chapters)
        assertEquals((1..10).map { "Chapter $it" }, projected.map { it.title })
        assertEquals(chapters, projected.mapIndexed { index, chapter -> chapter.copy(title = chapters[index].title) })
        assertEquals(listOf("Intro 1") + (1..9).map { "Chapter $it" }, ChapterNumbering(1).project(chapters).map { it.title })
    }

    @Test fun leadingNumberSupportsCommonSeparatorsAndZeroIndexedOpener() {
        val chapters = listOf(
            "00 - This Is How You Lose the Time War",
            "01. This Is How You Lose the Time War",
            "02_This Is How You Lose the Time War",
            "03: This Is How You Lose the Time War",
            "04 This Is How You Lose the Time War",
        ).mapIndexed { index, title -> AudioChapter(title, index, 0, 60_000) }
        assertEquals(listOf("Chapter 0", "Chapter 1", "Chapter 2", "Chapter 3", "Chapter 4"),
            ChapterNumbering().project(chapters).map { it.title })
    }

    @Test fun identicalUnnumberedChapterTitlesRenumberSequentially() {
        val chapters = (0 until 4).map { index ->
            AudioChapter("This Is How You Lose the Time War", 0, index * 30_000L, (index + 1) * 30_000L)
        }
        val projected = ChapterNumbering().project(chapters)
        assertEquals(listOf("Chapter 1", "Chapter 2", "Chapter 3", "Chapter 4"), projected.map { it.title })
        assertEquals(chapters, projected.mapIndexed { index, chapter -> chapter.copy(title = chapters[index].title) })

        val mixedCase = listOf("  Audio Track ", "audio track", "AUDIO TRACK")
            .mapIndexed { index, title -> AudioChapter(title, index, 0, 30_000) }
        assertEquals(listOf("Chapter 1", "Chapter 2", "Chapter 3"),
            ChapterNumbering().project(mixedCase).map { it.title })

        val repeatedYearTitle = listOf("2001: A Space Odyssey", "2001: A Space Odyssey")
            .mapIndexed { index, title -> AudioChapter(title, index, 0, 30_000) }
        assertEquals(listOf("Chapter 1", "Chapter 2"),
            ChapterNumbering().project(repeatedYearTitle).map { it.title })

        val blanks = listOf(AudioChapter("", 0, 0, 10_000), AudioChapter("   ", 0, 10_000, 20_000))
        assertSame(blanks, ChapterNumbering().project(blanks))
    }

    @Test fun mixedNamedOpenerAndCloserRemainUntouchedAroundIdenticalTitlesAndAvoidCollisions() {
        val framed = listOf(
            "Prologue",
            "This Is How You Lose the Time War",
            "This Is How You Lose the Time War",
            "This Is How You Lose the Time War",
            "Epilogue",
        ).mapIndexed { index, title -> AudioChapter(title, index, 0, 45_000) }
        assertEquals(listOf("Prologue", "Chapter 1", "Chapter 2", "Chapter 3", "Epilogue"),
            ChapterNumbering().project(framed).map { it.title })

        val colliding = listOf("Chapter 1", "Audio Track", "Audio Track", "Chapter 3", "Audio Track")
            .mapIndexed { index, title -> AudioChapter(title, index, 0, 45_000) }
        assertEquals(listOf("Chapter 1", "Chapter 2", "Chapter 4", "Chapter 3", "Chapter 5"),
            ChapterNumbering().project(colliding).map { it.title })
    }

    @Test fun distinctTitledChaptersWithLeadingNumbersAndYearsRemainUntouched() {
        val distinct = listOf(
            "01 - The Beginning",
            "02 - The Journey",
            "03 - The Return",
            "04 - Home",
        ).mapIndexed { index, title -> AudioChapter(title, index, 0, 60_000) }
        assertSame(distinct, ChapterNumbering().project(distinct))

        val years = listOf("Prologue", "1984: London", "2014: London", "Epilogue")
            .mapIndexed { index, title -> AudioChapter(title, index, 0, 60_000) }
        assertSame(years, ChapterNumbering().project(years))

        val bookNamedYear = listOf("01 - 1984", "02 - 1984")
            .mapIndexed { index, title -> AudioChapter(title, index, 0, 60_000) }
        assertEquals(listOf("Chapter 1", "Chapter 2"), ChapterNumbering().project(bookNamedYear).map { it.title })
    }

    @Test fun structuralSuffixesRemainSafeFromLeadingNumberRewrite() {
        val numberedChapters = listOf("01 - Chapter 1", "02 - Chapter 2", "03 - Chapter 3")
            .mapIndexed { index, title -> AudioChapter(title, index, 0, 60_000) }
        assertSame(numberedChapters, ChapterNumbering().project(numberedChapters))

        val repeatedPartHeading = listOf("01 - Part 1", "02 - Part 1", "03 - Part 2", "04 - Part 2")
            .mapIndexed { index, title -> AudioChapter(title, index, 0, 60_000) }
        assertSame(repeatedPartHeading, ChapterNumbering().project(repeatedPartHeading))

        val bareStructural = listOf("01 - Chapter", "02 - Chapter", "03 - Chapter")
            .mapIndexed { index, title -> AudioChapter(title, index, 0, 60_000) }
        assertSame(bareStructural, ChapterNumbering().project(bareStructural))

        val repeatedChapterOne = listOf("01 - Chapter 1", "02 - Chapter 1")
            .mapIndexed { index, title -> AudioChapter(title, index, 0, 60_000) }
        assertSame(repeatedChapterOne, ChapterNumbering().project(repeatedChapterOne))

        val bareRepeatedChapters = listOf("Chapter", "Chapter")
            .mapIndexed { index, title -> AudioChapter(title, index, 0, 60_000) }
        assertSame(bareRepeatedChapters, ChapterNumbering().project(bareRepeatedChapters))

        val repeatedInterludes = listOf("Opening", "Interlude", "Journey", "Interlude", "Ending")
            .mapIndexed { index, title -> AudioChapter(title, index, 0, 60_000) }
        assertSame(repeatedInterludes, ChapterNumbering().project(repeatedInterludes))

        val repeatedIdenticalPart = listOf("Book - Part 1", "Book - Part 1")
            .mapIndexed { index, title -> AudioChapter(title, index, 0, 60_000) }
        assertEquals(listOf("Part 1", "Part 1 (2)"),
            ChapterNumbering().project(repeatedIdenticalPart).map { it.title })
    }

}
