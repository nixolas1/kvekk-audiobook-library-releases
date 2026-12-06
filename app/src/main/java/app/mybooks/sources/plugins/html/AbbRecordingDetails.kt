package app.mybooks.sources.plugins.html

import app.mybooks.sources.AbbRecordingEvidence
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.SearchRanking
import org.jsoup.nodes.Document

/** Read only the exact public recording's title, author and audio filename cells. */
internal fun parseAbbRecordingEvidence(book: CatalogBook, doc: Document): AbbRecordingEvidence? {
    if (book.sourceId != "audiobookbay") return null
    val heading = doc.selectFirst("div.postTitle h1")?.text()?.trim() ?: return null
    if (SearchRanking.normalize(heading) != SearchRanking.normalize("${book.title} - ${book.author}")) return null
    val body = doc.selectFirst("div.postContent")?.text() ?: return null
    val author = Regex("Written by\\s+(.+?)\\s+Read by\\s", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1)?.trim() ?: return null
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
