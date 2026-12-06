package app.mybooks.sources

/** Cleans untrusted catalog text. Pure. */
object TextSanitizer {
    const val MAX_TITLE = 300
    const val MAX_AUTHOR = 300
    const val MAX_DESCRIPTION = 4000

    private val tagRegex = Regex("<[^>]*>")
    private val spaceRegex = Regex("\\s+")
    private val entities = mapOf("&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&nbsp;" to " ")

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

    /** Preserve publisher paragraph boundaries while decoding and removing markup. */
    fun paragraphs(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val blocks = raw.replace("\r\n", "\n").replace('\r', '\n')
            .replace(Regex("(?i)<br\\s*/?>|</?(?:p|div|li|blockquote|h[1-6])(?:\\s[^>]*)?>"), "\n\n")
        return blocks.split(Regex("\\n[ \\t]*\\n+"))
            .map { org.jsoup.Jsoup.parseBodyFragment(it).text().trim() }
            .filter { it.isNotEmpty() }.joinToString("\n\n")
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
        var s = tagRegex.replace(raw, " ")
        for ((k, v) in entities) s = s.replace(k, v)
        return spaceRegex.replace(s.filter { !it.isISOControl() || it.isWhitespace() }, " ").trim()
    }
}
