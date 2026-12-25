@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.mybooks.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.downloads.*
import app.mybooks.playback.*
import app.mybooks.sources.*
import app.mybooks.sources.audible.AudibleLoginRequest
import app.mybooks.sources.audible.AudibleSource
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import app.mybooks.R
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.flow.first

@Composable internal fun LibraryScreen(books: List<Book>, follows: List<Follow>, sort: LibrarySort, onSort: (LibrarySort) -> Unit, onBook: (Book) -> Unit, onPlay: (Book) -> Unit, filter: String, query: String, onClearQuery: () -> Unit, onShowAll: () -> Unit, onDiscover: () -> Unit, onUnfollow: (Follow) -> Unit, onBrowseFollow: (Follow) -> Unit, onBrowseSeries: (String, String) -> Unit, onLibraryAction: (List<Book>, LibraryAction) -> Unit, sourceNames: Map<String, String> = emptyMap(), refreshing: Boolean = false, onRefresh: () -> Unit = {}, onSearchExplore: (String) -> Unit = {}, bookActions: @Composable (Book, () -> Unit) -> Unit = { _, _ -> }, currentBookId: String? = null,
    descending: Boolean = sort.defaultDescending, onDirection: (Boolean) -> Unit = {}, searchActive: Boolean = query.isNotBlank(),
    selectedListId: String? = null, lists: List<LibraryList> = emptyList(), memberships: List<LibraryListMembership> = emptyList(),
    onManageBookLists: (Book) -> Unit = {}, cloudConnected: Boolean = false,
    onConnectCloud: () -> Unit = {}, onCreateList: (String) -> Unit = {},
    onMoveBook: suspend (bookId: String, from: String, to: String) -> Unit = { _, _, _ -> },
    suggestionsEnabled: Boolean = false, onSaveSuggestedList: (suspend (String, Set<String>) -> Unit)? = null,
    playerOpen: Boolean = false, releaseEntries: List<app.mybooks.sources.ReleaseEntry> = emptyList(),
    onOpenRelease: (app.mybooks.sources.ReleaseEntry) -> Unit = { onDiscover() },
    onOpenAgenda: (() -> Unit)? = null) {
    val context = LocalContext.current
    val displayPrefs = remember(context) { context.getSharedPreferences("library_display", android.content.Context.MODE_PRIVATE) }
    var seriesView by rememberSaveable { mutableStateOf(displayPrefs.getBoolean("series", true)) }
    var bookshelf by rememberSaveable { mutableStateOf(displayPrefs.getBoolean("bookshelf", false)) }
    var arranging by remember(bookshelf, selectedListId, filter, query) { mutableStateOf(false) }
    BackHandler(arranging) { arranging = false }
    val listBooks = remember(books, memberships, selectedListId) {
        val id = selectedListId
        if (id == null) books else {
            val memberIds = memberships.asSequence().filter { id == "default" || it.listId == id }.map { it.bookId }.toSet()
            books.filter { book -> if (id == "default") book.id !in memberIds else book.id in memberIds }
        }
    }
    var creatingList by rememberSaveable { mutableStateOf(false) }
    var displayOpen by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<LibrarySelection?>(null) }
    var sortOpen by remember { mutableStateOf(false) }
    var sourceOpen by remember { mutableStateOf(false) }
    var excludedSourceIds by rememberSaveable {
        mutableStateOf(displayPrefs.getStringSet("excluded_source_ids", null)?.toList())
    }
    val legacySourceFilter = remember(displayPrefs) { displayPrefs.getString("source_filter", "all") }
    val excludedSources = remember(excludedSourceIds, legacySourceFilter, books) {
        excludedSourceIds?.toSet() ?: migrateLibrarySourceFilter(legacySourceFilter, books)
    }
    fun setExcludedSources(excluded: Set<String>) {
        excludedSourceIds = excluded.toList()
        displayPrefs.edit().putStringSet("excluded_source_ids", excluded).remove("source_filter").apply()
    }
    // The library arrives asynchronously; migrate "Goodreads only" after its source IDs are known.
    LaunchedEffect(books, excludedSourceIds) {
        if (excludedSourceIds == null && books.isNotEmpty()) setExcludedSources(excludedSources)
    }
    var continueOpen by rememberSaveable { mutableStateOf(false) }
    BackHandler(continueOpen) { continueOpen = false }
    var assistantOpen by rememberSaveable { mutableStateOf(false) }
    // Turning suggestions off in Profile must not reopen a sheet whose saved state says it was open.
    LaunchedEffect(suggestionsEnabled, playerOpen, books.isEmpty()) {
        if (!suggestionsEnabled || playerOpen || books.isEmpty()) assistantOpen = false
    }
    // This destination does not change the listener's saved library settings.
    val projectionRequest = remember(listBooks, excludedSources, filter, sort, query, sourceNames, seriesView, descending, continueOpen, bookshelf) {
        LibraryProjectionRequest(listBooks, excludedSources, if (continueOpen) "All" else filter,
            if (continueOpen) LibrarySort.RECENT else if (bookshelf) LibrarySort.ADDED else sort, if (continueOpen) "" else query,
            sourceNames, seriesView && !bookshelf && !continueOpen, if (continueOpen || bookshelf) true else descending, continueOnly = continueOpen)
    }
    val completedProjection by produceState<Pair<LibraryProjection, List<BookListShelf>>?>(
        null, projectionRequest, books, lists, memberships
    ) {
        val projected = projectLibrary(projectionRequest)
        val allRows = if (!bookshelf) emptyList() else withContext(Dispatchers.Default) {
            val allBooks = if (projected.shown.size == books.size) projected.shown
                else sortedLibrary(books, LibrarySort.ADDED, "")
            bookshelfRows(allBooks, lists, memberships, null)
        }
        value = projected to allRows
    }
    // produceState retains its previous value until completion; never label that snapshot current.
    val projection = completedProjection?.first?.takeIf { it.request === projectionRequest }
    val sourceChoices = projection?.sourceChoices.orEmpty()
    val hiddenSourceCount = sourceChoices.count { it.id in excludedSources }
    val shown = projection?.shown.orEmpty()
    val shelves = projection?.shelves.orEmpty()
    val homeMode = sort == LibrarySort.HOME && !bookshelf && !continueOpen && filter == "All" && !searchActive
    val home = remember(shown, currentBookId, lists, memberships, releaseEntries, homeMode) {
        if (homeMode) buildLibraryHome(shown, currentBookId, lists, memberships, releaseEntries) else null
    }
    // Keep the list out of layout while preparing so its saved scroll position is not clamped
    // against a temporary one-row loading list (including after playback checkpoints).
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val continueListState = androidx.compose.foundation.lazy.rememberLazyListState()
    // Created once per shelf so the initial reveal never overrides a later manual scroll.
    val shelfStates = remember { mutableMapOf<String, androidx.compose.foundation.lazy.LazyListState>() }
    val bookshelfState = androidx.compose.foundation.lazy.rememberLazyListState()
    val allRows = completedProjection?.second.orEmpty()
    val bookRows = remember(allRows, shown, selectedListId, arranging) {
        if (allRows.isEmpty()) return@remember emptyList<BookListShelf>()
        val visible = shown.mapTo(mutableSetOf()) { it.id }
        allRows.mapNotNull { row ->
            if (selectedListId != null && row.id != selectedListId) return@mapNotNull null
            val members = row.books.filter { it.id in visible }
            if (members.isEmpty() && !(arranging && selectedListId == null)) null else row.copy(books = members)
        }
    }
    val rowOrder = rememberShelfOrder(bookshelfState, "rows", bookRows.map { it.id }, allRows.map { it.id }, arranging)
    val scope = rememberCoroutineScope()
    val move by rememberUpdatedState(onMoveBook)
    val drag = remember(bookshelfState) {
        BookshelfDrag(bookshelfState, context.getSharedPreferences("bookshelf_order", android.content.Context.MODE_PRIVATE), scope) {
            id, from, to -> move(id, from, to)
        }
    }
    // Wait for both Room and the saved order, independent of which lazy rows are composed.
    drag.pending?.let { pending ->
        if (!bookshelf || (!drag.saving && !pending.awaitingProjection(allRows, bookRows))) {
            SideEffect { drag.clearPending() }
        }
    }
    drag.multiple = remember(memberships) {
        memberships.groupingBy { it.bookId }.eachCount().filterValues { it > 1 }.keys
    }
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
    if (projection == null && books.isNotEmpty()) {
        Text("Loading library…", Modifier.fillMaxWidth().padding(24.dp), color = Muted)
    } else LazyColumn(modifier = Modifier.fillMaxSize().then(if (arranging) drag.gestures() else Modifier), state = if (continueOpen) continueListState else if (bookshelf) bookshelfState else listState, contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (continueOpen) item(key = "continue-header") {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { continueOpen = false }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to library") }
                Text("Continue listening", style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif)
            }
        }
        val continuePool = if (sort == LibrarySort.RECENT && currentBookId != null) (shown + visibleLibrarySources(listBooks, excludedSources)
            .filter { it.id == currentBookId && !it.isReadStatusOnly }).distinctBy { it.id } else shown
        val continuing = if (!homeMode && !bookshelf && !continueOpen && filter == "All" && !searchActive) continueListening(continuePool, currentBookId) else emptyList()
        // A normal item: the shelf scrolls away with the library instead of pinning above the list.
        if (continuing.isNotEmpty()) item(key = "continue-listening", contentType = "continue-listening") {
            Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Continue listening", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Serif)
                    TextButton(onClick = { continueOpen = true }) { Text("See all →") }
                }
                androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(continuing, key = { it.id }) { book ->
                            Surface(Modifier.width(250.dp).semantics { contentDescription = "Continue ${book.title}" }.combinedClickable(
                                onClickLabel = "Continue ${book.title}", onClick = { onPlay(book) }, onLongClickLabel = "Book options",
                                onLongClick = { selection = LibrarySelection(book.title, listOf(book), false) }),
                                shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Box(Modifier.size(54.dp, 72.dp)) { NaturalCover(book.title, book.coverUrl, Modifier.fillMaxSize()); LibraryCloudBadge(book, Modifier.align(Alignment.TopStart)) }
                                    Column(Modifier.weight(1f)) {
                                        Text(book.title, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(book.author, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        libraryProgress(book)?.let { LinearProgressIndicator(it, Modifier.fillMaxWidth().padding(top = 5.dp)) }
                                        Text(if (book.id == currentBookId) "Now playing" else libraryRemaining(book) ?: "In progress", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                        }
                    }
                }
            }
        }
        if (!continueOpen && (books.isNotEmpty() || filter == "On device" || filter == "In cloud")) {
            val controls: @Composable () -> Unit = {
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(start = 12.dp, end = 12.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (bookshelf) Box(Modifier.weight(1f)) {
                    if (arranging) TextButton(onClick = { arranging = false }) {
                        Icon(Icons.Rounded.Check, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Done")
                    } else {
                        val shelfCount = if (bookRows.size == 1) "1 shelf" else "${bookRows.size} shelves"
                        val bookCount = if (shown.size == 1) "1 book" else "${shown.size} books"
                        Text("$shelfCount · $bookCount", Modifier.padding(start = 12.dp),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else Box(Modifier.weight(1f)) {
                    TextButton(onClick = { sortOpen = true }, modifier = Modifier.semantics { contentDescription = "Sort library, currently ${sort.label}" },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)) {
                        Column(horizontalAlignment = Alignment.Start) {
                            Text(sort.label, style = MaterialTheme.typography.labelLarge)
                            Text(libraryHeaderCountLabel(books, shown, filter), style = MaterialTheme.typography.bodySmall)
                        }
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Rounded.ExpandMore, null, Modifier.size(20.dp))
                    }

                }
                // Suggestions only make sense with a populated library and an opt-in; nothing runs until the listener asks.
                if (suggestionsEnabled && !arranging && books.isNotEmpty()) IconButton(onClick = { assistantOpen = true }, modifier = Modifier.size(48.dp).semantics {
                    contentDescription = "Suggestions"
                }) {
                    Icon(Icons.Rounded.AutoAwesome, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box {
                    IconButton(onClick = { sourceOpen = true }, modifier = Modifier.size(48.dp).semantics {
                        contentDescription = "Filter library sources"
                        stateDescription = if (hiddenSourceCount == 0) "All sources shown" else "$hiddenSourceCount sources hidden"
                        selected = hiddenSourceCount > 0
                    }) {
                        BadgedBox(badge = { if (hiddenSourceCount > 0) Badge { Text("$hiddenSourceCount") } }) {
                            Icon(Icons.Rounded.FilterList, null,
                                tint = if (hiddenSourceCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    DropdownMenu(sourceOpen, onDismissRequest = { sourceOpen = false }) {
                        Text("Show sources", Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.titleSmall)
                        DropdownMenuItem(text = { Text("All sources") },
                            trailingIcon = { if (hiddenSourceCount == 0) Icon(Icons.Rounded.Check, null) },
                            onClick = { setExcludedSources(emptySet()) })
                        HorizontalDivider()
                        sourceChoices.forEach { choice ->
                            val visible = choice.id !in excludedSources
                            DropdownMenuItem(text = { Text(choice.label) },
                                leadingIcon = { Checkbox(visible, onCheckedChange = null) },
                                trailingIcon = { Text("${choice.count}", style = MaterialTheme.typography.bodySmall) },
                                modifier = Modifier.semantics {
                                    stateDescription = if (visible) "Shown" else "Hidden"
                                    toggleableState = if (visible) ToggleableState.On else ToggleableState.Off
                                    role = Role.Checkbox
                                },
                                onClick = { setExcludedSources(if (visible) excludedSources + choice.id else excludedSources - choice.id) })
                        }
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("Done") }, onClick = { sourceOpen = false })
                    }
                }
                Box {
                    IconButton(onClick = { displayOpen = true }) {
                        Icon(if (bookshelf) Icons.Rounded.LocalLibrary else if (seriesView) Icons.Rounded.ViewCarousel else Icons.AutoMirrored.Rounded.ViewList, "Library display")
                    }
                    DropdownMenu(displayOpen, onDismissRequest = { displayOpen = false }) {
                        listOf(true to "Series shelves", false to "Book list").forEach { (value, label) ->
                            DropdownMenuItem(text = { Text(label) }, leadingIcon = { Icon(if (value) Icons.Rounded.ViewCarousel else Icons.AutoMirrored.Rounded.ViewList, null) },
                                trailingIcon = { if (!homeMode && !bookshelf && seriesView == value) Icon(Icons.Rounded.Check, "Selected") },
                                onClick = {
                                    bookshelf = false; seriesView = value
                                    displayPrefs.edit().putBoolean("bookshelf", false).putBoolean("series", value).apply()
                                    if (sort == LibrarySort.HOME) onSort(LibrarySort.ADDED)
                                    displayOpen = false
                                })
                        }
                        DropdownMenuItem(text = { Text("Bookshelf") }, leadingIcon = { Icon(Icons.Rounded.LocalLibrary, null) },
                            trailingIcon = { if (bookshelf) Icon(Icons.Rounded.Check, "Selected") },
                            onClick = { bookshelf = true; displayPrefs.edit().putBoolean("bookshelf", true).apply(); displayOpen = false })
                        if (bookshelf && !arranging && shown.isNotEmpty()) {
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("Edit shelves") }, leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                                onClick = { displayOpen = false; arranging = true })
                        }
                    }
                }
                if (filter == "On device") IconButton(onClick = onRefresh, enabled = !refreshing, modifier = Modifier.semantics {
                    contentDescription = "Scan audiobook folder"
                    stateDescription = if (refreshing) "Scanning" else "Ready to scan"
                }) {
                    if (refreshing) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Rounded.Refresh, null)
                }
            } }
            if (bookshelf) stickyHeader(key = "library-controls") { controls() }
            else item { controls() }
        }
        if (homeMode && shown.isNotEmpty()) item(key = "library-home") {
            home?.let { LibraryHomeSection(it, onPlay, onBook, { book -> selection = LibrarySelection(book.title, listOf(book), false) }, onSort, onRelease = onOpenRelease, onAgenda = onOpenAgenda) }
        }
        if (shown.isEmpty()) item {
            if (continueOpen) EmptyShelf("No books in progress", "Your unfinished listens appear here after you start playing.", "Back to library", { continueOpen = false })
            else if (filter == "In cloud" && query.isBlank() && books.none { it.isInCloud }) EmptyShelf(
                "No books in the cloud",
                if (cloudConnected) "Sync your Audiobookshelf library. Audio stays on your server until you download it."
                else "Connect Audiobookshelf to sync your library. Audio stays on your server until you download it.",
                if (refreshing) "Syncing Audiobookshelf…" else if (cloudConnected) "Sync Audiobookshelf" else "Connect Audiobookshelf",
                { if (!refreshing) onConnectCloud() })
            else if (shown.isEmpty() && filter == "On device" && query.isBlank() && books.none { it.isOnDevice }) EmptyShelf("No audio on this device", "Scan your audiobook folder to find books stored here.", "Scan audiobook folder", onRefresh)
            else if (books.isEmpty() && query.isBlank()) EmptyShelf("Find your first listen", "Books you download appear here, ready to play.", "Browse books", onDiscover)
            else Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (query.isNotBlank()) "No books match “${query.trim()}”" else if (!bookshelf && sort == LibrarySort.RECENT) "No recently played books" else "No books here yet", fontFamily = FontFamily.Serif, fontSize = 22.sp)
                Text(if (query.isNotBlank()) "Search Explore for this title, or clear your library search." else if (!bookshelf && sort == LibrarySort.RECENT) "Only books you have played appear here. Choose Newest added to see imports." else "Books matching this filter will appear here.", Modifier.padding(top = 8.dp), color = Muted)
                if (query.isNotBlank()) {
                    Button(onClick = { onSearchExplore(query.trim()) }, modifier = Modifier.padding(top = 16.dp)) {
                        Icon(Icons.Rounded.Search, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Search in Explore")
                    }
                    TextButton(onClick = onClearQuery) { Text(stringResource(R.string.ui_clear_search_3b7ea5)) }
                }
                else if (!bookshelf && sort == LibrarySort.RECENT) TextButton(onClick = { onSort(LibrarySort.ADDED) }) { Text("Show newest added") }
                else if (excludedSources.isNotEmpty()) TextButton(onClick = { setExcludedSources(emptySet()) }) { Text("Show all sources") }
                else if (filter != "All") TextButton(onClick = onShowAll) { Text(stringResource(R.string.ui_show_all_books_b3f468)) }
            }
        }
        if (bookshelf && !continueOpen) {
            val byId = bookRows.associateBy { it.id }
            val allById = allRows.associateBy { it.id }
            items(rowOrder.ids, key = { it }, contentType = { "book-list-shelf" }) { id ->
                BookshelfRow(byId.getValue(id), allById.getValue(id), rowOrder, drag, arranging, onBook,
                    onOptions = { selection = LibrarySelection(it.title, listOf(it), false) })
            }
            if (bookRows.isNotEmpty() && selectedListId == null && !arranging && !searchActive && query.isBlank()) {
                item(key = "create-list", contentType = "create-list") {
                    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { creatingList = true }
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.primary)
                        Column {
                            Text("Create a list", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                            Text("Each list becomes a shelf when you add a book.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        } else if (!homeMode && seriesView && !continueOpen) {
            shelves.forEach { shelf ->
                item(key = "heading/${shelf.key}", contentType = "shelf-heading") {
                    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).then(if (shelf.isSeries) Modifier
                            .clickable(onClickLabel = "View series", role = androidx.compose.ui.semantics.Role.Button) { onBrowseSeries(shelf.title, shelf.books.first().author) }
                            .heightIn(min = 48.dp) else Modifier), verticalArrangement = Arrangement.Center) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(shelf.title, Modifier.weight(1f, fill = false), fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleLarge)
                                if (shelf.isSeries) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.padding(start = 4.dp).size(20.dp), tint = Muted)
                            }
                        }
                        if (shelf.isSeries) IconButton(onClick = {
                            val all = projection?.seriesBooks?.get(shelf.key).orEmpty()
                            selection = LibrarySelection(shelf.title, all, true)
                        }) { Icon(Icons.Rounded.MoreVert, "Options for ${shelf.title}") }
                    }
                }
                item(key = "shelf/${shelf.key}", contentType = "shelf") {
                    val shelfState = shelfStates.getOrPut(shelf.key) {
                        androidx.compose.foundation.lazy.LazyListState(if (shelf.isSeries) librarySeriesFocusIndex(shelf.books) else 0)
                    }
                    androidx.compose.foundation.lazy.LazyRow(state = shelfState, contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        items(shelf.books, key = { it.id }, contentType = { "shelf-book" }) { book ->
                            // Keep the standalone shelf stable without extending its clickable feedback.
                            Box(Modifier.width(132.dp).then(if (shelf.isSeries) Modifier else Modifier.height(246.dp))) {
                                Column(Modifier.width(132.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .combinedClickable(onClick = { onBook(book) }, onLongClickLabel = "Book options",
                                    onLongClick = { selection = LibrarySelection(book.title, listOf(book), false) })
                                    .semantics {
                                        stateDescription = libraryBookStatus(book)
                                        if (shelf.isSeries) contentDescription = book.title
                                    }.padding(bottom = 4.dp)) {
                                    // Standalone slots stay fixed even when a different jacket enters view.
                                    Box(Modifier.width(132.dp), contentAlignment = Alignment.TopCenter) {
                                        Box {
                                            if (shelf.isSeries) Cover(book.title, book.coverUrl, Modifier.width(132.dp).height(176.dp))
                                            else NaturalCover(book.title, book.coverUrl, Modifier.widthIn(max = 132.dp))
                                            libraryProgress(book)?.let { BookProgressBar(it) }
                                            LibraryCloudBadge(book, Modifier.align(Alignment.TopStart))
                                            val status = libraryBookStatus(book)
                                            if (status == "Saved for later" || status == "Audio missing") Surface(
                                                Modifier.align(Alignment.TopStart).padding(4.dp), shape = RoundedCornerShape(20.dp),
                                                color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                                Icon(if (status == "Saved for later") Icons.Rounded.Bookmark else Icons.Rounded.WarningAmber,
                                                    status, Modifier.padding(6.dp).size(20.dp))
                                            }
                                            if (book.hasAudio) FilledIconButton(onClick = { onPlay(book) }, Modifier.align(Alignment.BottomEnd).padding(4.dp)) {
                                                Icon(Icons.Rounded.PlayArrow, "Play ${book.title}")
                                            }
                                            if (book.finished) Surface(Modifier.align(Alignment.TopEnd).padding(4.dp), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                                                Icon(Icons.Rounded.Check, "Finished", Modifier.padding(6.dp).size(20.dp))
                                            }
                                        }
                                    }
                                    Text(if (shelf.isSeries) librarySeriesCardTitle(book.title, shelf.title, SearchRanking.seriesPosition(book.series)) else book.title,
                                        Modifier.padding(top = 6.dp), fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleSmall,
                                        minLines = 1,
                                        maxLines = if (shelf.isSeries) 3 else 2, overflow = TextOverflow.Ellipsis)
                                    val remaining = libraryRemaining(book)
                                    if (!shelf.isSeries && remaining != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(book.author, Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.bodySmall,
                                            minLines = 1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(remaining, color = Muted, style = MaterialTheme.typography.bodySmall, minLines = 1, maxLines = 1)
                                    } else {
                                        val subtitle = if (shelf.isSeries) remaining else book.author
                                        if (!subtitle.isNullOrBlank()) Text(subtitle, color = Muted, style = MaterialTheme.typography.bodySmall,
                                            minLines = 1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else if (!homeMode) items(shown, key = { it.id }, contentType = { "book-row" }) { book ->
            LibraryBookRow(book, onBook = { onBook(book) }, onPlay = { onPlay(book) },
                onOptions = { selection = LibrarySelection(book.title, listOf(book), false) })
        }
        if (!continueOpen && follows.isNotEmpty()) {
            item { Text(stringResource(R.string.ui_following_344b42), Modifier.padding(start = 24.dp, top = 18.dp), fontFamily = FontFamily.Serif, fontSize = 24.sp) }
            item { Text(stringResource(R.string.ui_open_an_author_or_series_to_browse_their_book_a8f20e), Modifier.padding(horizontal = 24.dp), color = Muted, style = MaterialTheme.typography.bodySmall) }
            items(follows, key = { "${it.kind}/${it.name}" }) { follow -> Row(Modifier.fillMaxWidth().clickable { onBrowseFollow(follow) }.padding(horizontal = 24.dp).heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(follow.name); Text(follow.kind.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall, color = Muted) }
                IconButton(onClick = { onUnfollow(follow) }) { Icon(Icons.Rounded.Close, "Unfollow ${follow.name}") }
            } }
        }
    }
    BookshelfOverlay(drag)
    }
    if (creatingList) LibraryListNameDialog(onDismiss = { creatingList = false }, onSave = { name ->
        creatingList = false
        onCreateList(name)
    })
    if (sortOpen) LibrarySortSheet(sort, descending, onSort, onDirection, onDismiss = { sortOpen = false })
    selection?.let { selected ->
        LibraryActionsSheet(selected, bookActions, onManageBookLists, onBrowseSeries, onLibraryAction,
            onDismiss = { selection = null })
    }
    if (suggestionsEnabled && assistantOpen && !playerOpen && books.isNotEmpty()) LibraryAssistantSheet(books, follows, onBook = onBook, onManageBookLists = onManageBookLists,
        onDismiss = { assistantOpen = false }, onSaveSuggestedList = onSaveSuggestedList)

}

/** Read-status rows only count as books under Finished; elsewhere they must not inflate the header. */
internal fun libraryHeaderCountLabel(books: List<Book>, shown: List<Book>, filter: String): String {
    val includeReadStatus = filter == "Finished"
    val total = if (includeReadStatus) books.size else books.count { !it.isReadStatusOnly }
    val visible = if (includeReadStatus) shown.size else shown.count { !it.isReadStatusOnly }
    val label = if (total == 1) "1 book" else "$total books"
    return if (visible == total) label else "$visible of $label"
}



