package app.mybooks.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSanitizerTest {
    @Test fun descriptionKeepsHtmlAndPlainTextParagraphs() {
        assertEquals("First & best.\n\nSecond paragraph.", TextSanitizer.description("<p>First &amp; best.</p><p>Second paragraph.</p>"))
        assertEquals("First.\n\nSecond.", TextSanitizer.description("First.\n\nSecond."))
    }

    @Test fun stripsHtmlAndCollapsesWhitespace() {
        assertEquals("Hello world & co", TextSanitizer.line("<b>Hello</b>\n\n world &amp;  co", 100))
        assertEquals("abc", TextSanitizer.line("abcdef", 3))
    }

    @Test fun dropsGeneratedRefusalText() {
        val real = "I can’t rewrite this into a meaningful catalog description because the source text contains no actual information. If you can provide the full publisher description, I'll gladly help."
        assertEquals("", TextSanitizer.description(real))
        assertEquals("", TextSanitizer.description("As an AI language model I cannot describe this."))
        assertEquals("", TextSanitizer.description("No description available"))
        assertEquals("", TextSanitizer.description(null))
    }

    @Test fun keepsLegitimateDescriptionsIncludingFirstPersonProse() {
        val d = "Carl is a former coal miner. \"I can't believe it,\" he says, as the source text of the prophecy burns."
        assertEquals(d, TextSanitizer.description(d))
        assertEquals("The publisher description of a dungeon.", TextSanitizer.description("The publisher description of a dungeon."))
    }

    @Test fun truncatesLongDescriptionsOnWordBoundary() {
        val out = TextSanitizer.description("word ".repeat(2000))
        assertTrue(out.length <= TextSanitizer.MAX_DESCRIPTION + 1)
        assertTrue(out.endsWith("word…"))
    }
    @Test fun boundsMalformedMarkupBeforeProcessing() {
        assertTrue(TextSanitizer.line("<".repeat(40_000), 300).length <= 300)
        assertTrue(TextSanitizer.paragraphs("<p ".repeat(12_000)).length <= 32_000)
        assertEquals("One\n\nTwo", TextSanitizer.paragraphs("One<br>Two"))
    }
}
