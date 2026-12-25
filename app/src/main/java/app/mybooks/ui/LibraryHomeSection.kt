@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.mybooks.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mybooks.data.*
import app.mybooks.sources.ReleaseEntry
import java.time.LocalDate

internal data class LibraryHome(val currentBookId: String?, val continueListening: List<Book>, val recentAdditions: List<Book>,
    val nextUp: List<Book>, val nextUpReasons: Map<String, String>, val recentlyReleased: List<ReleaseEntry>)

internal fun buildLibraryHome(books: List<Book>, currentBookId: String?, lists: List<LibraryList>,
    memberships: List<LibraryListMembership>, releaseEntries: List<ReleaseEntry> = emptyList(),
    today: LocalDate = LocalDate.now()): LibraryHome {
    val continuing = continueListening(books, currentBookId)
    val continueIds = continuing.mapTo(mutableSetOf()) { it.id }
    val additions = sortedLibrary(books.filterNot { it.isReadStatusOnly }, LibrarySort.ADDED, "").take(4)
    val upNextList = lists.firstOrNull { it.name.trim().equals("Up next", true) }
    val explicit = if (upNextList == null) emptyList() else memberships.asSequence()
        .filter { it.listId == upNextList.id }.mapNotNull { id -> books.firstOrNull { it.id == id.bookId } }
        .filter { it.hasAudio && !it.finished && it.id !in continueIds }
        .sortedWith(compareByDescending<Book> { it.addedAt }.thenBy { it.id }).toList()

    val seriesKeys = books.groupBy(::librarySeriesKey)
    val nextSeries = books.asSequence().filter { it.series != null && (it.finished || libraryInProgress(it)) }
        .mapNotNull { previous ->
            val key = librarySeriesKey(previous) ?: return@mapNotNull null
            val position = app.mybooks.sources.SearchRanking.seriesPosition(previous.series) ?: return@mapNotNull null
            seriesKeys[key].orEmpty().asSequence().filter { candidate -> candidate.id != previous.id && candidate.hasAudio && !candidate.finished &&
                candidate.id !in continueIds && librarySeriesKey(candidate) == key &&
                (app.mybooks.sources.SearchRanking.seriesPosition(candidate.series) ?: Double.MAX_VALUE) > position
            }.minWithOrNull(compareBy<Book> { app.mybooks.sources.SearchRanking.seriesPosition(it.series) ?: Double.MAX_VALUE }.thenBy { it.id })
        }.distinctBy { it.id }.toList()
    val fallback = sortedLibrary(books.filter { it.hasAudio && !it.finished && !libraryInProgress(it) && it.id !in continueIds }, LibrarySort.ADDED, "")
    val next = (nextSeries + explicit + fallback)
        .distinctBy { it.id }.take(5)
    val reasons = buildMap {
        nextSeries.forEach { book -> put(book.id, "Next in ${app.mybooks.sources.discoverySeries(book.series) ?: "your series"}") }
        explicit.forEach { putIfAbsent(it.id, "Up next") }
        fallback.forEach { putIfAbsent(it.id, "Start listening") }
    }
    val releases = releaseEntries.asSequence().filter { isRecentRelease(it, today) }
        .sortedByDescending { it.day }.distinctBy { it.workKey }.take(5).toList()
    return LibraryHome(currentBookId, continuing, additions, next, reasons, releases)
}

@Composable internal fun LibraryHomeSection(home: LibraryHome, onPlay: (Book) -> Unit, onBook: (Book) -> Unit,
    onOptions: (Book) -> Unit, onSort: (LibrarySort) -> Unit, onRelease: (ReleaseEntry) -> Unit = {},
    onAgenda: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (home.continueListening.isNotEmpty()) {
            HomeHeading("Continue listening")
            LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(home.continueListening, key = { "home-continue-${it.id}" }) { book ->
                    Surface(Modifier.width(300.dp).combinedClickable(onClickLabel = "Open ${book.title}", onClick = { onBook(book) },
                        onLongClickLabel = "Book options", onLongClick = { onOptions(book) }), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.size(72.dp, 96.dp)) { NaturalCover(book.title, book.coverUrl, Modifier.fillMaxSize()); LibraryCloudBadge(book, Modifier.align(Alignment.TopStart)) }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(book.title, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(book.author, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                LinearProgressIndicator(progress = { libraryProgress(book) ?: 0f }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                                Text(if (book.id == home.currentBookId) "Now playing" else libraryRemaining(book) ?: "In progress",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            FilledTonalIconButton(onClick = { onPlay(book) }, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.PlayArrow, "Play ${book.title}") }
                        }
                    }
                }
            }
        }
        if (home.recentAdditions.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Your recent additions", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Serif)
                TextButton(onClick = { onSort(LibrarySort.ADDED) }) { Text("See all") }
            }
            Surface(Modifier.fillMaxWidth().padding(horizontal = 24.dp), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column {
                    home.recentAdditions.forEachIndexed { index, book ->
                        if (index > 0) HorizontalDivider(Modifier.padding(start = 92.dp, end = 12.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))
                        HomeBookRow(book, onPlay, onBook, onOptions, Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                    }
                }
            }
        }
        HomeBookCards("Next up", home.nextUp, onPlay, onBook, onOptions) { book -> home.nextUpReasons[book.id] ?: "Up next" }
        if (home.recentlyReleased.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Recently released", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Serif)
                onAgenda?.let { openAgenda -> TextButton(onClick = openAgenda) { Text("See agenda") } }
            }
            Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                home.recentlyReleased.forEach { entry ->
                    Surface(Modifier.fillMaxWidth().clickable { onRelease(entry) }, shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            NaturalCover(entry.book.title, entry.book.coverUrl, Modifier.width(50.dp), maxHeight = 68.dp)
                            Column(Modifier.weight(1f)) {
                                Text(entry.book.title, fontFamily = FontFamily.Serif, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                entry.book.author.takeIf { it.isNotBlank() && !it.equals("Unknown author", true) }?.let { author ->
                                    Text(author, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                val released = releasedAgo(entry)
                                Text(if (!entry.available && entry.day != LocalDate.now()) "$released · Unconfirmed" else released,
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable private fun HomeHeading(text: String) { Text(text, Modifier.padding(start = 24.dp), style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Serif) }

@Composable private fun releasedAgo(entry: ReleaseEntry): String {
    val days = java.time.temporal.ChronoUnit.DAYS.between(entry.day ?: LocalDate.now(), LocalDate.now()).coerceAtLeast(0L)
    val context = androidx.compose.ui.platform.LocalContext.current
    return if (days == 0L) "Released today"
    else "Released " + context.resources.getQuantityString(app.mybooks.R.plurals.release_days_ago, days.toInt(), days.toInt())
}

@Composable private fun HomeBookRow(book: Book, onPlay: (Book) -> Unit, onBook: (Book) -> Unit, onOptions: (Book) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().heightIn(min = 76.dp).clickable { onBook(book) }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(56.dp, 68.dp)) { NaturalCover(book.title, book.coverUrl, Modifier.fillMaxSize()); LibraryCloudBadge(book, Modifier.align(Alignment.TopStart)) }
        Column(Modifier.weight(1f)) {
            Text(book.title, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(book.author, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (book.finished) "Finished" else libraryRemaining(book) ?: libraryBookStatus(book), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            libraryProgress(book)?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().padding(top = 3.dp)) }
        }
        if (book.hasAudio) IconButton(onClick = { onPlay(book) }, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.PlayArrow, "Play ${book.title}") }
        IconButton(onClick = { onOptions(book) }) { Icon(Icons.Rounded.MoreVert, "Options for ${book.title}") }
    }
}

@Composable private fun HomeBookCards(title: String, books: List<Book>, onPlay: (Book) -> Unit, onBook: (Book) -> Unit, onOptions: (Book) -> Unit, reason: (Book) -> String) {
    if (books.isEmpty()) return
    HomeHeading(title)
    Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        books.forEach { book ->
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Text(reason(book), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    HomeBookRow(book, onPlay, onBook, onOptions)
                }
            }
        }
    }
}
