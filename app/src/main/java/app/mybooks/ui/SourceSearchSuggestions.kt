package app.mybooks.ui

import java.util.Locale

private val sourceSearchWhitespace = Regex("\\s+")
private val sourceSearchSubtitle = Regex(":| [–—-] |\\(|\\[")
private val sourceSearchSeriesSuffix = Regex("(?:\\s*[,–—-]?\\s*\\b(?:book|vol\\.?|volume|part)\\s+\\d+(?:\\.\\d+)?|\\s*#\\s*\\d+(?:\\.\\d+)?|\\s+\\d+(?:\\.\\d+)?)$", RegexOption.IGNORE_CASE)
private val sourceSearchMinorWords = setOf("a", "an", "the", "of", "and", "or", "to", "for", "in", "on", "with")

/** Alternative manual searches only; these cuts never change the book's stored title. */
internal fun sourceSearchSuggestions(query: String, author: String?, series: String? = null, max: Int = 4): List<String> {
    if (max <= 0) return emptyList()
    fun clean(value: String) = value.trim().replace(sourceSearchWhitespace, " ")
    fun key(value: String) = clean(value).lowercase(Locale.ROOT)
    fun core(value: String) = value.replace(sourceSearchSeriesSuffix, "").trimEnd(' ', ',', '-', '–', '—')
    val title = clean(query)
    val firstAuthor = author?.substringBefore(',')?.let(::clean)?.takeIf { it.isNotBlank() && !it.equals("Unknown author", ignoreCase = true) }
    // Peer queries already contain the full author credit. Remove it before
    // proposing a title + surname variant so the surname is never appended twice.
    val titleOnly = if (firstAuthor != null && title.endsWith(" $firstAuthor", ignoreCase = true))
        title.dropLast(firstAuthor.length).trimEnd() else title
    val main = titleOnly.split(sourceSearchSubtitle, limit = 2).first().trim()
    val coreTitle = core(main)
    val candidates = mutableListOf(main, coreTitle)
    series?.let { candidates += core(clean(it)) }
    if (firstAuthor != null) {
        if (coreTitle.length >= 2 && key(coreTitle) != key(firstAuthor)) candidates += "$coreTitle ${firstAuthor.substringAfterLast(' ')}"
        candidates += firstAuthor
    }
    val words = title.split(' ')
    val significant = words.indices.filter { index ->
        words[index].any(Char::isLetterOrDigit) && words[index].lowercase(Locale.ROOT) !in sourceSearchMinorWords
    }
    if (significant.size > 4 && candidates.none { it.length >= 2 && it.length < title.length }) {
        // Retain articles and connecting words through the third significant word.
        candidates += words.take(significant[2] + 1).joinToString(" ")
    }
    return candidates.map(::clean).filter { it.length >= 2 && key(it) != key(title) }.distinctBy(::key).take(max)
}
