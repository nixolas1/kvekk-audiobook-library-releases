package app.mybooks.ui

import app.mybooks.companion.EpubIllustration
import app.mybooks.companion.IllustrationKind
import org.junit.Assert.*
import org.junit.Test

class CompanionViewerCaptionsTest {
    private fun illustration(alt: String, caption: String = "") =
        EpubIllustration("Images/a.jpg", alt, 3, 0, 800, 600, IllustrationKind.ILLUSTRATION, caption)

    @Test fun realCaptionsWinAndFileCodesFallBackToTheChapter() {
        assertEquals("The rabbit runs", illustrationCaption(illustration("", "The rabbit runs"), "Chapter 1"))
        assertEquals("A white rabbit", illustrationCaption(illustration("A white rabbit"), "Chapter 1"))
        assertEquals("1. Warriors in the Mist", illustrationCaption(illustration("f0010-01"), "1. Warriors in the Mist"))
        assertEquals("Contents", illustrationCaption(illustration("f00003-01"), "Contents"))
    }

    @Test fun altThatRepeatsTheChapterIsNotShownTwice() {
        assertEquals("Map", illustrationCaption(illustration("Map"), "Map"))
        assertEquals("Front", illustrationCaption(illustration("front"), "Front"))
    }

    @Test fun fileCodesAreRecognised() {
        listOf("00009", "book1", "front_01", "img 01", "f0010-01", "x").forEach { assertTrue(it, looksLikeFileCode(it)) }
        listOf("Map", "Ex libris", "Créditos", "The White Rabbit", "Chapter 1 plate", "Illustration 2: the harbour")
            .forEach { assertFalse(it, looksLikeFileCode(it)) }
    }
}
