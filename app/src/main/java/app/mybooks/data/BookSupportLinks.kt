package app.mybooks.data

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.librarything.canonicalIsbn
import java.net.URLEncoder

/** Completed acquisition proves origin; refreshed catalog metadata and unknown legacy origins do not. */
fun shouldOfferBookSupport(book: Book): Boolean = book.finished &&
    !book.acquisitionId.isNullOrBlank() && book.acquisitionSourceId == "audiobookbay"

/** A supplied recording ISBN is explicit provider evidence; general work metadata stays a title/author lookup. */
fun worldCatLookupUrl(book: CatalogBook, recordingIsbn: String? = null): String {
    val isbn = recordingIsbn?.let(::canonicalIsbn)
    if (isbn != null) return "https://search.worldcat.org/isbn/$isbn"
    val author = book.author.takeUnless { it.isBlank() || it.equals("Unknown author", true) }
    val query = "ti:${book.title.trim()}" + author?.let { " au:${it.trim()}" }.orEmpty()
    return "https://search.worldcat.org/search?q=${URLEncoder.encode(query, "UTF-8")}"
}
