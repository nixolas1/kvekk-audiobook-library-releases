package app.mybooks.sources

/** Cleans untrusted catalog text. Pure. */
object TextSanitizer {
    const val MAX_TITLE = 300
    const val MAX_AUTHOR = 300
    const val MAX_DESCRIPTION = 16_000

    private const val MAX_INPUT = 64_000
    private fun stripTags(raw: String): String {
        val text = raw.take(MAX_INPUT)
        val out = StringBuilder(text.length)
        var start = 0
        while (start < text.length) {
            val open = text.indexOf('<', start)
            if (open < 0) { out.append(text, start, text.length); break }
            out.append(text, start, open)
            val close = text.indexOf('>', open + 1)
            if (close < 0) { out.append(text, open, text.length); break }
            out.append(' ')
            start = close + 1
        }
        return out.toString()
    }
    private val spaceRegex = Regex("\\s+")
    private val entities = mapOf("&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&nbsp;" to " ")
    /** Paired bold/italic asterisk markers only when delimiters stand clear of words and URL paths. */
    private val boldItalicMarkdown = Regex("(?<![\\p{L}\\p{N}*/])\\*\\*\\*(?!\\s)([^*\\n]+?)(?<!\\s)\\*\\*\\*(?![\\p{L}\\p{N}*/])")
    private val boldMarkdown = Regex("(?<![\\p{L}\\p{N}*/])\\*\\*(?!\\s)([^*\\n]+?)(?<!\\s)\\*\\*(?![\\p{L}\\p{N}*/])")
    private val italicMarkdown = Regex("(?<![\\p{L}\\p{N}*/])\\*(?!\\s)([^*\\n]+?)(?<!\\s)\\*(?![\\p{L}\\p{N}*/])")

    private val refusalStart = Regex(
        "^(i can't|i cannot|i won't|i am unable to|i'm unable to) (rewrite|write|provide|help|create|generate|summarize|summarise|paraphrase|describe|produce)\\b" +
            "|^(i'm|i am) sorry, but i\\b|^as an ai\\b|^unfortunately, i (can't|cannot|don't have)",
    )
    private val refusalMarkers = listOf(
        "source text", "publisher description", "catalog description", "language model",
        "if you can provide", "provide the full", "i'll gladly", "i would be happy to", "i'd be happy to",
        "rewrite this", "paraphrase", "without inventing",
    )
    private val placeholders = setOf(
        "no description available", "no description", "description not available", "n/a", "tbd", "coming soon", "null", "undefined",
    )

    /** Single-line text: tags stripped, whitespace collapsed, bounded. */
    fun line(raw: String?, max: Int): String = collapse(raw).take(max).trim()

    /**
     * Returns a description safe to show, or "" for empty, placeholder, or generated-refusal text
     * (observed in AudiobookDB for some releases).
     */
    fun description(raw: String?): String {
        val text = paragraphs(raw)
        if (text.isEmpty()) return ""
        val norm = text.lowercase().replace('’', '\'').replace('‘', '\'')
        if (norm in placeholders) return ""
        if (refusalStart.containsMatchIn(norm)) return ""
        if (refusalMarkers.count { it in norm } >= 1 && looksGeneratedMeta(norm)) return ""
        return truncate(text, MAX_DESCRIPTION)
    }

    private val trailingEllipsis = Regex("(?:\\.{3,}|…+|\\.\\s*\\.\\s*\\.)[\"'”’)\\]]*\\s*$")

    /** True when a catalog snippet was cut off by the provider (Goodreads `auto_complete` and similar end in `...` / `…`). */
    fun isTruncatedSnippet(text: String): Boolean = trailingEllipsis.containsMatchIn(text)

    /** An ellipsis can also end a whole publisher summary dramatically, so a snippet must be this much longer to outrank a whole text. */
    private const val RICH_SNIPPET_FACTOR = 16

    private fun completenessLength(text: String): Int =
        if (isTruncatedSnippet(text)) text.length else text.length * RICH_SNIPPET_FACTOR

    /** The most complete description: a whole text beats an ellipsis-truncated snippet unless the snippet is far richer, then the longest wins; ties keep the earlier candidate. */
    fun bestDescription(candidates: Iterable<String>): String = candidates.filter { it.isNotBlank() }
        .maxWithOrNull(compareBy<String> { completenessLength(it) }.thenBy { !isTruncatedSnippet(it) }).orEmpty()

    /** A whole summary from an audio provider is the publisher's text for the recording; a longer catalog or generated blurb only fills a missing or cut-off one. */
    fun bestWorkDescription(offers: List<CatalogBook>, metadataOnly: (String) -> Boolean): String {
        val (metadata, audio) = offers.partition { metadataOnly(it.sourceId) }
        val audioBest = bestDescription(audio.map { it.description })
        if (audioBest.isNotBlank() && !isTruncatedSnippet(audioBest)) return audioBest
        return bestDescription(audio.map { it.description } + metadata.map { it.description })
    }

    /** Preserve publisher paragraph boundaries while decoding and removing markup. */
    fun paragraphs(raw: String?): String {
        val text = raw?.take(MAX_INPUT) ?: return ""
        if (text.isBlank()) return ""
        val blocks = buildString {
            var at = 0
            while (at < text.length) {
                val open = text.indexOf('<', at)
                if (open < 0) { append(text, at, text.length); break }
                append(text, at, open)
                val close = text.indexOf('>', open + 1)
                if (close < 0) { append(text, open, text.length); break }
                val tag = text.substring(open + 1, close).trimStart().removePrefix("/")
                    .takeWhile { it.isLetterOrDigit() }.lowercase()
                if (tag in setOf("br", "p", "div", "li", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6")) append("\n\n")
                else append(text, open, close + 1)
                at = close + 1
            }
        }.replace("\r\n", "\n").replace('\r', '\n')
        return blocks.split(Regex("\\n[ \\t]*\\n+"))
            .map { stripInlineMarkdown(org.jsoup.Jsoup.parseBodyFragment(it).text().trim()) }
            .filter { it.isNotEmpty() }.joinToString("\n\n")
    }

    private fun stripInlineMarkdown(text: String): String {
        var current = text
        repeat(3) {
            val next = italicMarkdown.replace(
                boldMarkdown.replace(
                    boldItalicMarkdown.replace(current) { it.groupValues[1] }
                ) { it.groupValues[1] }
            ) { it.groupValues[1] }
            if (next == current) return current
            current = next
        }
        return current
    }

    /** A marker alone could appear in legitimate prose; require an assistant-style cue too. */
    private fun looksGeneratedMeta(norm: String): Boolean =
        listOf("i can't rewrite", "i cannot rewrite", "you can provide", "there's nothing to", "there is nothing to", "i'll gladly", "happy to help")
            .any { it in norm } || refusalMarkers.count { it in norm } >= 2

    private fun truncate(text: String, max: Int): String {
        if (text.length <= max) return text
        val cut = text.substring(0, max)
        val sp = cut.lastIndexOf(' ')
        return (if (sp > max / 2) cut.substring(0, sp) else cut).trimEnd() + "…"
    }

    private fun collapse(raw: String?): String {
        if (raw == null) return ""
        var s = stripTags(raw)
        for ((k, v) in entities) s = s.replace(k, v)
        return spaceRegex.replace(s.filter { !it.isISOControl() || it.isWhitespace() }, " ").trim()
    }
}
