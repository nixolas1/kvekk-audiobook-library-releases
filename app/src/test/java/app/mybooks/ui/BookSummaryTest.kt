package app.mybooks.ui

import org.junit.Assert.*
import org.junit.Test

class BookSummaryTest {
    @Test fun preservesPublisherParagraphsAndDecodesMarkup() {
        assertEquals("First & finest.\n\nSecond paragraph.", readableBookSummary("<p>First &amp; finest.</p><p>Second <b>paragraph.</b></p>"))
    }
    @Test fun formatsFlattenedProseWithoutChangingWordsOrPunctuation() {
        val text = "Mara follows the river toward home, carrying the map her father left behind. ".repeat(14).trim()
        val formatted = readableBookSummary(text)
        assertTrue(formatted.contains("\n\n"))
        assertEquals(text, formatted.replace("\n\n", " "))
    }
    @Test fun leavesShortCopyAndExistingParagraphsAlone() {
        assertEquals("Brief description.", readableBookSummary("Brief description."))
        val text = "One sentence. ".repeat(50).trim() + "\n\nPublisher closing paragraph."
        assertEquals(text, readableBookSummary(text))
    }
    @Test fun doesNotSplitASentenceToReachACharacterLimit() {
        val text = "a long sentence ".repeat(70).trim()
        assertEquals(text, readableBookSummary(text))
    }
    @Test fun keepsTypographicPunctuationAndLongFlattenedSummariesInFull() {
        val sentence = "Despite this—or maybe because of it—the “Kings’ Eat” stands in the city’s heart. "
        val text = sentence.repeat(120).trim()
        assertTrue(text.length > 4000)
        assertEquals(text, readableBookSummary(text).replace("\n\n", " "))
        assertEquals("It—he said—’counts.’", readableBookSummary("It—he said—’counts.’"))
    }
}
