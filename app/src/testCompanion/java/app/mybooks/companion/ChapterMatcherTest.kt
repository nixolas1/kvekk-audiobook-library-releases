package app.mybooks.companion

import org.junit.Assert.*
import org.junit.Test

class ChapterMatcherTest {
    @Test fun mapsTitlesAndApproximatesInOrder() {
        val book = EpubAnalyzer.analyze(tempEpub())
        val matches = ChapterMatcher.match(listOf("Introduction", "Chapter 1: Warriors in the Mist", "Chapter 2", "Epilogue"), book)
        assertEquals(listOf(1, 1, 2, 2), matches.map { it.docIndex })
        assertFalse(matches[1].approximate)
        assertTrue(matches.first().approximate)
        assertEquals("1. Warriors in the Mist", matches[1].toc!!.label)
        assertTrue(matches.zipWithNext().all { (a, b) -> a.docIndex <= b.docIndex })
    }
    @Test fun approximateIntroductionDoesNotHideEarlierExactChapter() {
        val book = EpubAnalyzer.analyze(tempEpub()).let { original ->
            original.copy(
                documents = List(20) { i -> EpubDocument("$i.xhtml", null, 10, i < 5, i > 16, emptyList()) },
                toc = (1..12).map { i -> TocEntry("$i: Chapter title $i", "${i + 4}.xhtml", 0) },
            )
        }
        val matches = ChapterMatcher.match(listOf("Introduction", "Chapter 1: Chapter title 1", "Chapter 2: Chapter title 2", "Chapter 3: Chapter title 3", "Epilogue"), book)
        assertEquals(listOf(5, 5, 6, 7), matches.take(4).map { it.docIndex })
        assertFalse(matches[1].approximate)
        assertTrue(matches.zipWithNext().all { (a, b) -> a.docIndex <= b.docIndex })
    }
    @Test fun numeralMismatchCannotMatch() {
        assertEquals(0f, ChapterMatcher.score("Chapter 10", "Chapter 1"))
        assertEquals(0f, ChapterMatcher.score("Chapter X: Warriors", "1. Warriors"))
        assertEquals(1f, ChapterMatcher.score("Chapter II: The Nämes", "2. The Names"))
    }
    @Test fun blankAndMissingTocAreApproximate() {
        val book = EpubAnalyzer.analyze(tempEpub()).copy(toc = emptyList())
        val matches = ChapterMatcher.match(listOf("", "", ""), book)
        assertTrue(matches.all { it.approximate && it.toc == null })
        assertTrue(matches.zipWithNext().all { (a, b) -> a.docIndex <= b.docIndex })
    }
}
