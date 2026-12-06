package app.mybooks.playback

import app.mybooks.data.Book

/** A voice playback request selects existing local audio; it never starts acquisition. */
internal fun voiceSearchBook(books: List<Book>, query: String?): Book? {
    val local = books.filter(::drivingBookEligible)
    val search = query?.trim().orEmpty()
    return if (search.isEmpty()) local.filter { !it.finished && it.lastPlayedAt > 0 }
        .sortedWith(compareByDescending<Book> { it.lastPlayedAt }.thenBy { it.id }).firstOrNull()
    else drivingSearch(local, search).firstOrNull()
}
