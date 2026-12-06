package app.mybooks.ui

import app.mybooks.data.Book
import app.mybooks.data.LibrarySort
import app.mybooks.data.hasAudio
import app.mybooks.data.isInCloud
import app.mybooks.data.isOnDevice
import app.mybooks.data.isReadStatusOnly
import app.mybooks.data.sortedLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One immutable UI request; identity prevents a previous request being displayed as current. */
internal class LibraryProjectionRequest(
    val books: List<Book>,
    val excludedSources: Set<String>,
    val filter: String,
    val sort: LibrarySort,
    val query: String,
    val sourceNames: Map<String, String>,
    val seriesView: Boolean,
    val descending: Boolean = sort.defaultDescending,
    val continueOnly: Boolean = false,
)

internal data class LibraryProjection(
    val request: LibraryProjectionRequest,
    val sourceChoices: List<LibrarySourceChoice>,
    val shown: List<Book>,
    val shelves: List<LibraryShelf>,
    val seriesBooks: Map<String?, List<Book>>,
)

/** Normalization, source counting, sorting and grouping never run on the Compose thread. */
internal suspend fun projectLibrary(request: LibraryProjectionRequest): LibraryProjection = withContext(Dispatchers.Default) {
    val choices = librarySourceChoices(request.books, request.sourceNames)
    val visible = visibleLibrarySources(request.books, request.excludedSources).filter {
        when (request.filter) {
            "On device" -> it.isOnDevice
            "In cloud" -> it.isInCloud
            "Not started" -> !it.finished && it.lastPlayedAt == 0L && it.trackIndex == 0 && it.positionMs == 0L
            "Finished" -> it.finished
            "Saved" -> !it.hasAudio && !it.isReadStatusOnly
            else -> true
        }
    }
    ensureActive()
    // Restored/imported progress can have no playback timestamp. It still belongs in Continue.
    val shown = if (request.continueOnly) visible.filter { it.hasAudio && libraryInProgress(it) }
        .sortedWith(compareByDescending<Book> { it.lastPlayedAt }.thenBy { it.id })
    else sortedLibrary(visible, request.sort, request.query, request.descending)
    val shelves = if (request.seriesView) libraryShelves(shown) else emptyList()
    val seriesBooks = if (request.seriesView) request.books.groupBy(::librarySeriesKey) else emptyMap()
    ensureActive()
    LibraryProjection(request, choices, shown, shelves, seriesBooks)
}
