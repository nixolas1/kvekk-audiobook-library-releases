package app.mybooks.ui

import app.mybooks.data.Book

internal data class LibrarySourceChoice(val id: String, val label: String, val count: Int)

/** Only the saved book source selects visibility; enriched URLs and metadata are irrelevant. */
internal fun librarySourceId(book: Book): String = book.sourceId?.takeUnless(String::isBlank).orEmpty()

internal fun librarySourceChoices(books: List<Book>, sourceNames: Map<String, String>): List<LibrarySourceChoice> =
    books.groupingBy(::librarySourceId).eachCount().map { (id, count) ->
        val fallback = when (id) {
            "" -> "Other / local books"
            "goodreads" -> "Goodreads"
            "audible" -> "Audible"
            "librivox" -> "LibriVox"
            "libby" -> "Libby"
            "hoopla" -> "Hoopla"
            "annas-archive" -> "Anna’s Archive"
            "audiobookbay" -> "Audiobook Bay"
            "soulseek" -> "Soulseek"
            else -> id
        }
        val label = if (id == "no.deichman.libby") "Libby" else sourceNames[id]?.takeIf(String::isNotBlank) ?: fallback
        LibrarySourceChoice(id, label, count)
    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })

internal fun migrateLibrarySourceFilter(legacy: String?, books: List<Book>): Set<String> = when (legacy) {
    "goodreads" -> books.map(::librarySourceId).filterNot { it == "goodreads" }.toSet()
    "without_goodreads" -> setOf("goodreads")
    else -> emptySet()
}

internal fun visibleLibrarySources(books: List<Book>, excluded: Set<String>): List<Book> =
    books.filterNot { librarySourceId(it) in excluded }
