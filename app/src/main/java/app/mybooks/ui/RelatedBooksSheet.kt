@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mybooks.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.PersonAddAlt1
import androidx.compose.material.icons.rounded.PlaylistRemove
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.sources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale

internal enum class RelatedBookSort(val label: String) {
    BEST("Best match"), TITLE("Title"), NEWEST("Release date: new to old"),
    OLDEST("Release date: old to new"), SHORTEST("Length: short to long"), LONGEST("Length: long to short")
}

/** Sort only facts on the displayed recording; missing/invalid facts always come last. */
internal fun orderRelatedBooks(groups: List<CatalogGroup>, sort: RelatedBookSort): List<CatalogGroup> {
    fun date(group: CatalogGroup) = runCatching { LocalDate.parse(group.book.releaseDate) }.getOrNull()
    val title = compareBy<CatalogGroup> { it.book.title.lowercase(Locale.ROOT) }
    return when (sort) {
        RelatedBookSort.BEST -> groups
        RelatedBookSort.TITLE -> groups.sortedWith(title)
        RelatedBookSort.NEWEST, RelatedBookSort.OLDEST -> groups.sortedWith(
            compareBy<CatalogGroup> { date(it) == null }.thenComparator { a, b ->
                val left = date(a); val right = date(b)
                if (left == null || right == null) 0 else if (sort == RelatedBookSort.NEWEST) right.compareTo(left) else left.compareTo(right)
            }.then(title))
        RelatedBookSort.SHORTEST, RelatedBookSort.LONGEST -> groups.sortedWith(
            compareBy<CatalogGroup> { it.book.durationMs <= 0 }.thenComparator { a, b ->
                if (a.book.durationMs <= 0 || b.book.durationMs <= 0) 0
                else if (sort == RelatedBookSort.LONGEST) b.book.durationMs.compareTo(a.book.durationMs)
                else a.book.durationMs.compareTo(b.book.durationMs)
            }.then(title))
    }
}

internal fun relatedTargetFollows(target: DiscoveryTarget, follows: List<Follow>): List<Follow> =
    follows.filter { discoveryFollows(listOf(it)).any { normalized -> normalized.key == target.key } }

/** Layered over the existing book, preserving its tab and scroll position. */
@Composable internal fun RelatedBooksSheet(app: AudiobookApp, target: DiscoveryTarget, onDismiss: () -> Unit, onOpenBook: (CatalogGroup) -> Unit, onPlay: (Book) -> Unit = {}) {
    val saved by app.library.books.collectAsStateWithLifecycle(emptyList())
    val languageFilter by remember(app) { LanguagePreferences.get(app) }.filter.collectAsStateWithLifecycle()
    var readSeed by remember { mutableStateOf<CatalogBook?>(null) }
    var readUndo by remember { mutableStateOf<SeriesReadUndo?>(null) }
    var books by remember(target) { mutableStateOf(emptyList<CatalogBook>()) }
    var loading by remember(target) { mutableStateOf(true) }
    var warning by remember(target) { mutableStateOf<String?>(null) }
    val follows by app.library.dao.observeFollows().collectAsStateWithLifecycle(emptyList())
    readSeed?.let { seed -> SeriesReadSelectionSheet(seed, books + saved.map { it.discoveryBook() },
        load = { value, force, cached -> app.discovery.load(value, force, cached) },
        save = { value, checked -> readUndo = app.library.markSeriesRead(value, checked) },
        onDiscovered = { books = (books + it).distinctBy { book -> book.sourceId to book.id } },
        onDismiss = { readSeed = null }) }
    val scope = rememberCoroutineScope()
    val matchingFollows = relatedTargetFollows(target, follows)
    val releaseRepository = remember(app) { ReleaseRepository(app) }
    val releaseState by releaseRepository.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pendingSubscription by remember(target) { mutableStateOf<Boolean?>(null) }
    var notificationsNotice by remember(target) { mutableStateOf<String?>(null) }
    fun applySubscription(enabled: Boolean) {
        scope.launch {
            if (enabled && matchingFollows.isEmpty()) {
                app.library.dao.follow(Follow(target.kind, target.name))
            }
            withContext(Dispatchers.IO) { releaseRepository.setFollowSubscribed(target, enabled) }
        }
    }
    fun notifySubscriptionChanged(enabled: Boolean) {
        val text = if (enabled) "Release alerts on for ${target.name}" else "Release alerts off for ${target.name}"
        Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show()
    }
    fun notifyNotificationsOff() {
        notificationsNotice = FOLLOW_NOTIFICATIONS_OFF_MESSAGE
        Toast.makeText(context.applicationContext, FOLLOW_NOTIFICATIONS_OFF_MESSAGE, Toast.LENGTH_LONG).show()
    }
    val subscriptionPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val pending = pendingSubscription
        pendingSubscription = null
        if (pending != null) {
            applySubscription(pending)
            if (pending && (!granted || !followNotificationsAllowed(context))) notifyNotificationsOff()
            else {
                notificationsNotice = null
                notifySubscriptionChanged(pending)
            }
        }
    }
    fun requestSubscription(enabled: Boolean) {
        if (enabled && Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingSubscription = true
            subscriptionPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            applySubscription(enabled)
            if (enabled && !followNotificationsAllowed(context)) notifyNotificationsOff()
            else {
                notificationsNotice = null
                notifySubscriptionChanged(enabled)
            }
        }
    }
    LaunchedEffect(target) {
        try { val result = app.discovery.load(target, onCached = { books = it.books }); books = result.books; warning = result.warning }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { warning = "Books could not be loaded. Close and try again." }
        finally { loading = false }
    }
    val visibleBooks = remember(books, languageFilter) { books.filterLanguages(languageFilter) }
    val canSubscribe = target.kind == "author" || target.kind == "series"
    RelatedBooksSheetContent(target, visibleBooks, loading, warning, matchingFollows.isNotEmpty(), onToggleFollow = {
        scope.launch {
            if (matchingFollows.isEmpty()) app.library.dao.follow(Follow(target.kind, target.name))
            else {
                matchingFollows.forEach { app.library.dao.unfollow(it) }
                if (target.key in releaseState.subscribedFollows) {
                    withContext(Dispatchers.IO) { releaseRepository.setFollowSubscribed(target, false) }
                }
                notificationsNotice = null
            }
        }
    }, onDismiss, onOpenBook, saved, onPlay, { readSeed = it }, undoNotice = {
        SeriesReadUndoNotice(readUndo, onUndo = { readUndo?.let { undo -> scope.launch { app.library.undoSeriesRead(undo); readUndo = null } } }, onDismiss = { readUndo = null })
    }, subscribed = target.key in releaseState.subscribedFollows,
        onSubscriptionChange = if (canSubscribe) ::requestSubscription else null,
        notificationsNotice = notificationsNotice,
        onDismissNotificationsNotice = { notificationsNotice = null })
}

/** Separate content keeps header, sorting and follow interactions reproducible without network access. */
@Composable internal fun RelatedBooksSheetContent(
    target: DiscoveryTarget, books: List<CatalogBook>, loading: Boolean, warning: String?, following: Boolean,
    onToggleFollow: () -> Unit, onDismiss: () -> Unit, onOpenBook: (CatalogGroup) -> Unit,
    saved: List<Book> = emptyList(), onPlay: (Book) -> Unit = {}, onRead: (CatalogBook) -> Unit = {},
    undoNotice: @Composable () -> Unit = {},
    subscribed: Boolean = false,
    onSubscriptionChange: ((Boolean) -> Unit)? = null,
    notificationsNotice: String? = null,
    onDismissNotificationsNotice: () -> Unit = {},
) {
    var sort by rememberSaveable(target.key) { mutableStateOf(RelatedBookSort.BEST) }
    var sortMenu by remember { mutableStateOf(false) }
    val groups = remember(books, sort) { orderRelatedBooks(groupCatalog(books), sort) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper,
    ) {
        SheetSystemBars()
        Column(Modifier.fillMaxHeight()) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp), verticalAlignment = Alignment.Top) {
                if (target.kind != "series") Text(target.name, Modifier.weight(1f).padding(top = 8.dp), style = MaterialTheme.typography.titleLarge)
                else Spacer(Modifier.weight(1f))
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Back to book details") }
            }
            undoNotice()
            notificationsNotice?.let { notice ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(notice, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Muted)
                    TextButton(onClick = onDismissNotificationsNotice) { Text("Dismiss") }
                }
            }
            if (target.kind != "series") FlowRow(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                if (target.kind == "author") {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedButton(onClick = onToggleFollow, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(if (target.kind == "series") { if (following) Icons.Rounded.PlaylistRemove else Icons.Rounded.PlaylistAdd } else { if (following) Icons.Rounded.PersonRemove else Icons.Rounded.PersonAddAlt1 }, null)
                            Spacer(Modifier.width(8.dp)); Text(if (following) "Unfollow ${target.kind}" else "Follow ${target.kind}")
                        }
                        onSubscriptionChange?.let { onChange ->
                            IconButton(
                                onClick = { onChange(!subscribed) },
                                modifier = Modifier.size(48.dp).semantics {
                                    selected = subscribed
                                    stateDescription = if (subscribed) "Subscribed" else "Not subscribed"
                                },
                            ) {
                                Icon(
                                    if (subscribed) Icons.Rounded.NotificationsActive else Icons.Outlined.NotificationsNone,
                                    contentDescription = if (subscribed) "Unsubscribe from ${target.name} notifications" else "Subscribe to ${target.name} notifications",
                                    tint = if (subscribed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                if (target.kind != "series") Box {
                    TextButton(onClick = { sortMenu = true }) {
                        Text(sort.label); Icon(Icons.Rounded.ExpandMore, "Sort books")
                    }
                    DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                        RelatedBookSort.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(option.label) }, onClick = { sort = option; sortMenu = false })
                        }
                    }
                }
            }
            if (loading && target.kind != "series") LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!loading && books.isEmpty()) warning?.let {
                Text(it, Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            if (target.kind == "series") SeriesDetailScreen(target, books, saved, loading, following,
                onToggleFollow, onRead, onPlay, onOpenBook, Modifier.weight(1f),
                subscribed = subscribed, onSubscriptionChange = onSubscriptionChange)
            else LazyColumn(Modifier.weight(1f)) {
                itemsIndexed(groups, key = { _, group -> group.key }) { index, group ->
                    if (index > 0) HorizontalDivider(
                        Modifier.padding(horizontal = 24.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )
                    val book = group.book
                    BookRow(book.title, book.author, book.coverUrl, book.series.orEmpty(),
                        meta = formatLength(book.durationMs).orEmpty(),
                        release = notableRelease(book.releaseDate), onClick = { onOpenBook(group) })
                }
                if (!loading && groups.isEmpty()) item { Text("No matching books found.", Modifier.padding(24.dp), color = Muted) }
            }
        }
    }
}
