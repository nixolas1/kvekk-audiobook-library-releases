package app.mybooks.ui

import app.mybooks.data.Book
import app.mybooks.downloads.LibbyReference
import app.mybooks.sources.libby.LibbyLibrary

/** A card identifies the loan, never the public library route. Missing verified scope means no guessed link. */
internal fun libbyDownloadRecoveryUrl(reference: String, books: List<Book>, loanLibraryKey: String? = null): String? {
    val (_, titleId) = LibbyReference.decode(reference) ?: return null
    if (!titleId.matches(Regex("[0-9]+"))) return null
    val persistedKeys = books.filter { it.sourceId == "no.deichman.libby" && it.acquisitionUri == reference }
        .mapNotNull { book ->
            val parts = book.sourceBookId?.split(':') ?: return@mapNotNull null
            parts.takeIf { it.size == 2 && it[1] == titleId }?.first()
        }.filter { LibbyLibrary.KEY.matches(it) }.distinct()
    val key = loanLibraryKey?.takeIf { LibbyLibrary.KEY.matches(it) } ?: persistedKeys.singleOrNull() ?: return null
    val url = "https://libbyapp.com/library/$key/everything/page-1/$titleId"
    return url.takeIf(::isOfficialLibbyDestination)
}
