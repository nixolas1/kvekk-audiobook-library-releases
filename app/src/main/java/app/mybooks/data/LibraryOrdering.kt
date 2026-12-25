package app.mybooks.data

import java.text.Normalizer
import java.time.LocalDate

enum class LibrarySort(val label: String, val defaultDescending: Boolean = false) {
    HOME("Home"), RECENT("Recently played", true), ADDED("Newest added", true), RELEASE_DATE("Release date", true),
    DURATION("Length"), TITLE("Title"), AUTHOR("Author"), NARRATOR("Narrator"), SIZE("Size", true);
    fun directionLabel(descending: Boolean) = when (this) {
        RECENT, ADDED, RELEASE_DATE -> if (descending) "New → old" else "Old → new"
        DURATION -> if (descending) "Long → short" else "Short → long"
        SIZE -> if (descending) "Large → small" else "Small → large"
        HOME -> "Curated"
        else -> if (descending) "Z–A" else "A–Z"
    }
}

/** Saved names are an upgrade contract, independent of the criteria shown in the sheet. */
fun librarySortFromSaved(name: String?): LibrarySort = mapOf(
    "HOME" to LibrarySort.HOME, "RECENT" to LibrarySort.RECENT, "ADDED" to LibrarySort.ADDED, "TITLE" to LibrarySort.TITLE,
    "AUTHOR" to LibrarySort.AUTHOR, "RELEASE_DATE" to LibrarySort.RELEASE_DATE,
    "DURATION" to LibrarySort.DURATION, "SIZE" to LibrarySort.SIZE, "NARRATOR" to LibrarySort.NARRATOR,
)[name] ?: LibrarySort.ADDED

private fun fold(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()

private fun knownAuthor(book: Book) = book.author.isNotBlank() && !book.author.equals("Unknown author", ignoreCase = true)

private fun releaseKey(book: Book): String? = book.releaseDate?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess }

private val byTitle = compareBy<Book>({ fold(it.title) }, { it.title })
private val byAuthorThenTitle = compareBy<Book>({ fold(it.author) }, { it.author }).then(byTitle)
private val deterministic = byTitle.then(byAuthorThenTitle).thenBy { it.id }

/** A catalog completion remembers status without claiming an explicit library addition.
 * Negative is reserved; legacy zero/unknown dates remain ordinary library entries. */
internal const val READ_STATUS_ADDED_AT = -1L
val Book.isReadStatusOnly: Boolean get() = addedAt == READ_STATUS_ADDED_AT
internal fun Book.asLibraryAddition(now: Long = System.currentTimeMillis()): Book =
    if (isReadStatusOnly) copy(addedAt = now) else this

/** Books with an unknown value always come last, whichever the direction; ties fall back to title, author, id. */
private fun <T : Comparable<T>> unknownLast(key: (Book) -> T?, descending: Boolean) = Comparator<Book> { a, b ->
    val x = key(a); val y = key(b)
    when {
        x == null && y == null -> 0
        x == null -> 1
        y == null -> -1
        descending -> y.compareTo(x)
        else -> x.compareTo(y)
    }
}

fun sortedLibrary(books: List<Book>, sort: LibrarySort, query: String, descending: Boolean = sort.defaultDescending): List<Book> {
    val terms = fold(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
    val matching = if (terms.isEmpty()) books else books.filter { book ->
        val haystack = fold(listOfNotNull(book.title, book.author, book.series, book.narrator).joinToString("\n"))
        terms.all { it in haystack }
    }
    // "Newest added" ties put playable books before saved-for-later bookmarks; zero is a legacy unknown date.
    // "Recently played" breaks ties by addition date in the chosen direction.
    val order: Comparator<Book> = when (sort) {
        LibrarySort.HOME -> compareByDescending<Book> { it.hasAudio && !it.finished && (it.positionMs > 0 || it.trackIndex > 0) }
            .thenByDescending { it.lastPlayedAt }.thenByDescending { it.addedAt }
        LibrarySort.RECENT -> unknownLast({ b -> b.lastPlayedAt.takeIf { it > 0 } }, descending)
            .then(unknownLast({ b -> b.addedAt.takeIf { it > 0 } }, descending))
        LibrarySort.ADDED -> unknownLast({ b -> b.addedAt.takeIf { it > 0 } }, descending).thenByDescending { it.hasAudio }
        LibrarySort.TITLE -> if (descending) byTitle.reversed() else byTitle
        LibrarySort.AUTHOR -> unknownLast({ b -> fold(b.author).takeIf { knownAuthor(b) } }, descending)
        LibrarySort.NARRATOR -> unknownLast({ b -> b.narrator?.takeIf { it.isNotBlank() }?.let(::fold) }, descending)
        LibrarySort.RELEASE_DATE -> unknownLast(::releaseKey, descending)
        LibrarySort.DURATION -> unknownLast({ b -> b.durationMs.takeIf { it > 0 } }, descending)
        LibrarySort.SIZE -> unknownLast({ b -> b.sizeBytes.takeIf { it > 0 } }, descending)
    }
    // Shelf imports and manually finished books are not listening events. Only a recorded
    // playback timestamp establishes recency; keep undated progress available in other sorts.
    val eligible = if (sort == LibrarySort.RECENT) matching.filter { it.lastPlayedAt > 0 } else matching
    return eligible.sortedWith(compareBy<Book> { it.isReadStatusOnly }.then(order).then(deterministic))
}
