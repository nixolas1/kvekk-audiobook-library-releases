package app.mybooks.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val out = TextSanitizer.description("word ".repeat(4000))
        assertTrue(out.length <= TextSanitizer.MAX_DESCRIPTION + 1)
        assertTrue(out.endsWith("word…"))
    }
    @Test fun boundsMalformedMarkupBeforeProcessing() {
        assertTrue(TextSanitizer.line("<".repeat(40_000), 300).length <= 300)
        assertTrue(TextSanitizer.paragraphs("<p ".repeat(12_000)).length <= 64_000)
        assertEquals("One\n\nTwo", TextSanitizer.paragraphs("One<br>Two"))
    }

    @Test fun keepsLongPublisherSummariesUpToTheNewLimit() {
        val paragraph = "A complete publisher paragraph with its own punctuation. ".repeat(20).trim()
        val long = (1..8).joinToString("\n\n") { paragraph.replaceFirst("A complete", "Paragraph $it is a complete") }
        assertTrue(long.length > 4000)
        assertEquals(long, TextSanitizer.description("<p>" + long.replace("\n\n", "</p><p>") + "</p>"))
        assertTrue(TextSanitizer.description(long).length > 4000 && !TextSanitizer.description(long).endsWith("…"))
        val tooLong = TextSanitizer.description(long + "\n\n" + paragraph.repeat(12))
        assertTrue(tooLong.length <= TextSanitizer.MAX_DESCRIPTION + 1 && tooLong.endsWith("…"))
    }

    @Test fun preservesTypographicPunctuationEntitiesAndInlineBoundaries() {
        val html = "<p>Despite this&#8212;or &rsquo;maybe&rsquo;—the &ldquo;Kings&rsquo; Eat&rdquo; in the city’s <i>heart</i>.</p>" +
            "<p>Next &mdash; paragraph &amp; a <b>bold</b> word.</p><br>Third—line’s end."
        assertEquals("Despite this—or ’maybe’—the “Kings’ Eat” in the city’s heart.\n\nNext — paragraph & a bold word.\n\nThird—line’s end.",
            TextSanitizer.description(html))
        val gluedUpstream = "Despite thisor maybe because of ithe"
        assertEquals(gluedUpstream, TextSanitizer.description(gluedUpstream))
    }

    @Test fun stillRejectsPlaceholdersAndRefusalsOfAnyLength() {
        assertEquals("", TextSanitizer.description("No description available"))
        assertEquals("", TextSanitizer.description("As an AI language model I cannot describe this. ".repeat(300)))
        assertEquals("", TextSanitizer.description("<p> </p>".repeat(5000)))
    }

    @Test fun bestDescriptionPrefersCompleteOverTruncatedThenLongest() {
        val complete = "A short but complete description."
        val snippet = "A much longer catalog snippet that the provider cut off mid-sentence because the list view only shows"
        assertTrue(TextSanitizer.isTruncatedSnippet("$snippet..."))
        assertTrue(TextSanitizer.isTruncatedSnippet("$snippet…"))
        assertTrue(TextSanitizer.isTruncatedSnippet("$snippet. . ."))
        assertTrue(TextSanitizer.isTruncatedSnippet("“$snippet...”"))
        assertFalse(TextSanitizer.isTruncatedSnippet("$snippet, and so on."))
        assertEquals(complete, TextSanitizer.bestDescription(listOf(snippet + "...", complete)))
        assertEquals(complete, TextSanitizer.bestDescription(listOf(complete, "x".repeat(410) + "…")))
        assertEquals(snippet + "...", TextSanitizer.bestDescription(listOf("Short...", snippet + "...")))
        val longer = "$complete It also explains the stakes."
        assertEquals(longer, TextSanitizer.bestDescription(listOf(complete, longer)))
        assertEquals(complete, TextSanitizer.bestDescription(listOf(complete, complete)))
        assertEquals("", TextSanitizer.bestDescription(listOf("", "   ")))
        assertEquals("", TextSanitizer.bestDescription(emptyList()))
    }

    @Test fun farRicherEllipsisSummaryBeatsATinyCompleteBlurb() {
        val rich = "The publisher summary that explains the whole plot ".repeat(18).trim() + "..."
        val tiny = "Great read!"
        assertTrue(rich.length > 800 && TextSanitizer.isTruncatedSnippet(rich))
        assertEquals(rich, TextSanitizer.bestDescription(listOf(tiny, rich)))
        assertEquals(rich, TextSanitizer.bestDescription(listOf(rich, tiny)))
        assertEquals(tiny, TextSanitizer.bestDescription(listOf(tiny, "Short...")))
        val summary = "s".repeat(799) + "…"
        assertEquals("c".repeat(50), TextSanitizer.bestDescription(listOf(summary, "c".repeat(50))))
        assertEquals(summary, TextSanitizer.bestDescription(listOf(summary, "c".repeat(49))))
    }
}
