package app.mybooks.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.graphics.vector.ImageVector
import app.mybooks.data.Book
import app.mybooks.data.hasAudio
import app.mybooks.data.isInCloud
import app.mybooks.data.isOnDevice
import app.mybooks.data.isReadStatusOnly
import app.mybooks.sources.*

internal data class LibraryShelf(val key: String, val title: String, val books: List<Book>, val isSeries: Boolean)
internal data class LibrarySelection(val title: String, val books: List<Book>, val series: Boolean)
internal const val LIBRARY_STANDALONE_SHELF_TITLE = "Standalones"
internal enum class LibraryAction(val icon: ImageVector) {
    COVER(Icons.Rounded.Image), FINISHED(Icons.Rounded.CheckCircleOutline), UNREAD(Icons.Rounded.RadioButtonUnchecked),
    DELETE_FILES(Icons.Rounded.DeleteOutline), REMOVE(Icons.Rounded.RemoveCircleOutline);
    val destructive get() = this == REMOVE || this == DELETE_FILES
    fun subtitle(series: Boolean) = when (this) {
        COVER -> "Choose an image from your device"
        FINISHED -> if (series) "Marks every book in the series as listened" else "Moves it out of your in-progress listens"
        UNREAD -> if (series) "Clears finished status; keeps listening positions and history" else "Keeps your listening position and history"
        DELETE_FILES -> "Permanently delete audio; books and progress stay"
        REMOVE -> if (series) "Removes the series and its listening history" else "Removes it and its listening history; audio files stay"
    }
    fun label(series: Boolean) = when (this) {
        COVER -> "Change cover art"
        FINISHED -> if (series) "Mark series as finished" else "Mark as finished"
        UNREAD -> if (series) "Mark series as not finished" else "Mark as not finished"
        DELETE_FILES -> if (series) "Delete series files" else "Delete files"
        REMOVE -> if (series) "Remove series from library" else "Remove from library"
    }
}

/** Remote streams and missing placeholders have no local file to review for deletion. */
internal fun libraryHasDeletableFiles(book: Book): Boolean = book.tracks.any { track ->
    !track.uri.startsWith("missing:") && (
        track.uri.startsWith("file:") || track.uri.startsWith("content:") ||
            track.offlinePackage && book.acquisitionId != null
    )
}

/** Different authors can publish identically named series; never combine their destructive actions. */
internal fun librarySeriesKey(book: Book): String? = discoverySeries(book.series)?.let {
    val authors = seriesAuthorIdentity(book.author)
    val identity = if (authors.isEmpty() || "unknown author" in authors) "unknown:${book.id}" else authors.joinToString(";")
    "${discoveryName(it)}|$identity"
}

/** Shelf order follows the selected library sort; each series itself always follows reading order. */
internal fun libraryShelves(books: List<Book>): List<LibraryShelf> {
    val shelves = books.filterNot { it.isReadStatusOnly }.groupBy { librarySeriesKey(it) ?: "standalone" }.map { (key, entries) ->
        val series = key != "standalone"
        LibraryShelf(key, if (series) discoverySeries(entries.first().series).orEmpty() else LIBRARY_STANDALONE_SHELF_TITLE,
            if (series) entries.map { it to (SearchRanking.seriesPosition(it.series) ?: Double.MAX_VALUE) }
                .sortedWith(compareBy<Pair<Book, Double>> { it.second }.thenBy { it.first.title })
                .map { it.first } else entries,
            series)
    }
    val readStatuses = books.filter { it.isReadStatusOnly }
    return if (readStatuses.isEmpty()) shelves else shelves + LibraryShelf("read-status", "Previously read", readStatuses, false)
}

/** Keep the distinguishing title on series shelves, without changing the book's stored title. */
internal fun librarySeriesCardTitle(title: String, seriesName: String, position: Double?): String {
    val words = Regex("[\\p{L}\\p{M}\\p{N}]+").findAll(title).toList()
    val seriesWords = SearchRanking.normalize(seriesName).split(' ').filter { it.isNotEmpty() }
    if (seriesWords.isEmpty()) return title
    val starts = words.indices.filter { index ->
        index + seriesWords.size <= words.size && seriesWords.indices.all { offset ->
            SearchRanking.normalize(words[index + offset].value) == seriesWords[offset]
        }
    }
    if (starts.isEmpty()) return title
    val remainder = buildString {
        var end = 0
        starts.forEach { start ->
            val first = words[start].range.first
            if (first >= end) {
                append(title.substring(end, first))
                end = words[start + seriesWords.lastIndex].range.last + 1
            }
        }
        append(title.substring(end))
    }
    val marker = Regex("(?i)(?:(?:book|bk|vol\\.?|volume|part)\\s+)?#?\\s*(\\d+(?:\\.\\d+)?)")
    val segments = remainder.split(Regex(":|\\s+[-–—]\\s+|[,()\\[\\]]"))
        .map { it.trim { char -> char.isWhitespace() || char in "-–—" } }.filter { it.isNotEmpty() }
        .map { it to marker.matchEntire(it)?.groupValues?.get(1)?.toDoubleOrNull() }
    val kept = if (segments.any { it.second == null }) segments.filter { (_, value) ->
        value == null || position != null && value != position
    } else segments.take(1)
    val result = kept.joinToString(": ") { it.first }
    val number = position?.let { java.math.BigDecimal.valueOf(it).stripTrailingZeros().toPlainString() }
    if (result.isEmpty()) return number?.let { "Book $it" } ?: title
    if (number != null && !Regex("(?<![\\p{L}\\p{N}.])${Regex.escape(number)}(?![\\p{L}\\p{N}.])").containsMatchIn(result))
        return "Book $number: $result"
    return result
}

/** Shelf index to reveal first: latest-played unfinished book, else the first unfinished one, else the start. */
internal fun librarySeriesFocusIndex(books: List<Book>): Int {
    val recent = books.withIndex().filter { !it.value.finished && it.value.lastPlayedAt > 0 }.maxByOrNull { it.value.lastPlayedAt }
    return recent?.index ?: books.indexOfFirst { !it.finished }.coerceAtLeast(0)
}

internal fun libraryBookStatus(book: Book) = when {
    book.finished -> "Finished"
    book.tracks.any { it.uri.startsWith("missing:") } -> "Audio missing"
    !book.hasAudio -> "Saved for later"
    book.positionMs > 0 || book.trackIndex > 0 -> "Continue"
    book.isInCloud -> "In cloud"
    book.isOnDevice -> "On device"
    else -> "Audio available"
}
