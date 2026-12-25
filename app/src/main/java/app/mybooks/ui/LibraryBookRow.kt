package app.mybooks.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mybooks.data.Book
import app.mybooks.data.hasAudio
import app.mybooks.data.isInCloud

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable internal fun LibraryBookRow(book: Book, onBook: () -> Unit, onPlay: () -> Unit, onOptions: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 88.dp).combinedClickable(onClick = onBook, onLongClick = onOptions)
        .padding(start = 24.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(64.dp)) {
            Cover(book.title, book.coverUrl, Modifier.fillMaxSize())
            libraryProgress(book)?.let { BookProgressBar(it) }
            LibraryCloudBadge(book, Modifier.align(Alignment.TopStart))
            if (book.finished) Icon(Icons.Rounded.CheckCircle, "Finished", Modifier.align(Alignment.TopEnd).size(20.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Column(Modifier.weight(1f)) {
            Text(book.title, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(book.author, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val status = libraryBookStatus(book)
            val detail = when (status) {
                "Finished", "Saved for later", "Audio missing" -> status
                else -> joinMeta(libraryRemaining(book), formatBytes(sizeOf(book)))
            }
            notableRelease(book.releaseDate)?.let { release ->
                Text(release, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (detail.isNotBlank()) Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row {
            if (book.hasAudio) IconButton(onClick = onPlay) { Icon(Icons.Rounded.PlayArrow, "Play ${book.title}") }
            IconButton(onClick = onOptions) { Icon(Icons.Rounded.MoreVert, "Options for ${book.title}") }
        }
    }
}

/** Unknown preceding track lengths must not invent full-book progress. */
internal fun libraryElapsed(book: Book): Long? {
    if (book.trackIndex !in book.tracks.indices) return if (book.trackIndex == 0) book.positionMs else null
    val previous = book.tracks.take(book.trackIndex)
    if (previous.any { it.durationMs <= 0 }) return null
    return previous.sumOf { it.durationMs } + book.positionMs
}
internal fun libraryInProgress(book: Book): Boolean = !book.finished && (book.positionMs > 0 || book.trackIndex > 0)
internal fun libraryProgress(book: Book): Float? = when {
    book.finished -> 1f
    !libraryInProgress(book) -> null
    else -> lengthOf(book).takeIf { it > 0 }?.let { total -> libraryElapsed(book)?.let { (it.toFloat() / total).coerceIn(0f, 1f) } }
}
internal fun libraryRemaining(book: Book): String? = if (!libraryInProgress(book)) null else
    lengthOf(book).takeIf { it > 0 }?.let { total -> libraryElapsed(book)?.let { formatLength((total - it).coerceAtLeast(0))?.plus(" left") } }
/** The active book stays in the strip even before its first checkpoint; finished and unstarted others drop out. */
internal fun continueListening(books: List<Book>, currentBookId: String?): List<Book> = books.filter {
    it.hasAudio && !it.finished && (libraryInProgress(it) || it.id == currentBookId)
}.sortedWith(compareByDescending<Book> { it.id == currentBookId }.thenByDescending { it.lastPlayedAt }.thenBy { it.id }).take(6)

/** Matches existing cover status badges, leaving progress and playback controls unobstructed. */
@Composable internal fun LibraryCloudBadge(book: Book, modifier: Modifier = Modifier) {
    if (book.isInCloud) Surface(
        modifier.padding(4.dp), shape = androidx.compose.foundation.shape.CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Icon(Icons.Rounded.CloudQueue, "In cloud", Modifier.padding(4.dp).size(16.dp))
    }
}
