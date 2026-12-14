package app.mybooks.sources.plugins.html

import app.mybooks.sources.AbbRecordingEvidence
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.SearchRanking
import org.jsoup.nodes.Document

private const val WRITTEN_BY = "Written by"
private const val READ_BY = "Read by"
private const val PATTERN_SPACES = " \t\n\u000B\u000C\r"

/** Read only the exact public recording's title, author and audio filename cells. */
internal fun parseAbbRecordingEvidence(book: CatalogBook, doc: Document): AbbRecordingEvidence? {
    if (book.sourceId != "audiobookbay") return null
    val heading = doc.selectFirst("div.postTitle h1")?.text()?.trim() ?: return null
    if (SearchRanking.normalize(heading) != SearchRanking.normalize("${book.title} - ${book.author}")) return null
    val body = doc.selectFirst("div.postContent")?.text() ?: return null
    val author = writtenByReadByAuthor(body) ?: return null
    if (SearchRanking.normalize(author) != SearchRanking.normalize(book.author)) return null
    val audio = Regex("(?i)^(.{1,400}\\.(?:m4a|m4b|mp3|aac|ogg|opus|flac|wav))(?:\\s+\\d+(?:\\.\\d+)?\\s*(?:[KMGT]?Bs?|bytes))?$")
    val files = doc.select("table tr td:first-child").asSequence().mapNotNull { audio.matchEntire(it.text().trim())?.groupValues?.get(1) }
        .take(301).toList()
    if (files.isEmpty() || files.size > 300) return null
    // Retain a few normalized factual claims, never a chapter list or page HTML.
    val claims = files.map { name -> name.replace(Regex("(?i)\\.(?:m4a|m4b|mp3|aac|ogg|opus|flac|wav)$"), "")
        .replace(Regex("(?i)((?:book|volume|vol)\\s*\\d+(?:\\.\\d+)?)\\s+-\\s+\\d{2,}$"), "$1")
        .replace(Regex("(?i)part\\s*\\d+"), "part") }.distinct()
    if (claims.size > 16) return null
    return AbbRecordingEvidence(book.title, book.author, claims)
}

/**
 * Linear stand-in for `Written by\s+(.+?)\s+Read by\s`: that lazy group rescans to the end of the page for every
 * "Written by" a hostile post adds without "Read by". Each literal is scanned once, in order: the first "Written by"
 * followed by whitespace wins and pairs with the first "Read by" that whitespace both precedes and follows.
 */
internal fun writtenByReadByAuthor(body: String): String? {
    var writtenBy = body.indexOf(WRITTEN_BY, ignoreCase = true)
    while (writtenBy >= 0 && !body.patternSpaceAt(writtenBy + WRITTEN_BY.length)) {
        writtenBy = body.indexOf(WRITTEN_BY, writtenBy + 1, ignoreCase = true)
    }
    if (writtenBy < 0) return null
    var authorStart = writtenBy + WRITTEN_BY.length
    while (body.patternSpaceAt(authorStart)) authorStart++
    var readBy = body.indexOf(READ_BY, authorStart + 2, ignoreCase = true)
    while (readBy >= 0 && !(body.patternSpaceAt(readBy - 1) && body.patternSpaceAt(readBy + READ_BY.length))) {
        readBy = body.indexOf(READ_BY, readBy + 1, ignoreCase = true)
    }
    if (readBy >= 0) return body.substring(authorStart, readBy).trim()
    // No later "Read by": the lazy group can only fall back to the leading whitespace, which needs three or more characters.
    val whitespaceOnly = authorStart - writtenBy - WRITTEN_BY.length >= 3 &&
        body.patternSpaceAt(authorStart + READ_BY.length) &&
        body.regionMatches(authorStart, READ_BY, 0, READ_BY.length, ignoreCase = true)
    return if (whitespaceOnly) "" else null
}

private fun String.patternSpaceAt(index: Int): Boolean = index in indices && this[index] in PATTERN_SPACES
