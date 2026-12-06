package app.mybooks.ui

import app.mybooks.sources.TextSanitizer
import java.text.BreakIterator
import java.util.Locale

/** Display-only recovery for old catalog records whose publisher paragraphs were flattened. */
internal fun readableBookSummary(raw: String): String {
    val text = TextSanitizer.paragraphs(raw)
    if ("\n\n" in text || text.length < 600) return text
    val sentences = BreakIterator.getSentenceInstance(Locale.ROOT).apply { setText(text) }
    val paragraphs = mutableListOf<String>()
    var paragraphStart = 0
    var boundary = sentences.first()
    while (boundary != BreakIterator.DONE) {
        if (boundary - paragraphStart >= 450 && text.length - boundary >= 140) {
            paragraphs += text.substring(paragraphStart, boundary).trim()
            paragraphStart = boundary
        }
        boundary = sentences.next()
    }
    paragraphs += text.substring(paragraphStart).trim()
    return paragraphs.joinToString("\n\n")
}
