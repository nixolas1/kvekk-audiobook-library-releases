@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mybooks.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.mybooks.assistant.AssistantMode
import app.mybooks.assistant.AssistantResult
import app.mybooks.assistant.LibraryAssistant
import app.mybooks.assistant.NanoEngine
import app.mybooks.assistant.NanoStatus
import app.mybooks.data.Book
import app.mybooks.data.Follow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val primaryModes = listOf(AssistantMode.RECOMMEND to "Next up", AssistantMode.LIST to "List",
    AssistantMode.SIMILAR to "Similar", AssistantMode.SHORT to "Short")
private val modelOnly = setOf(AssistantMode.MOOD, AssistantMode.SUMMARY)

/** The modes whose app-chosen candidates the language model may reorder, or whose description it may summarize. The others never touch it. */
private val modelModes = setOf(AssistantMode.RECOMMEND, AssistantMode.LIST, AssistantMode.MOOD, AssistantMode.SUMMARY)

private val AssistantMode.action: String get() = when (this) {
    AssistantMode.RECOMMEND -> "Find my next listen"
    AssistantMode.LIST -> "Build list"
    AssistantMode.MOOD -> "Match my mood"
    AssistantMode.SIMILAR -> "Find similar books"
    AssistantMode.SHORT -> "Find short listens"
    AssistantMode.RESUME -> "Pick something to resume"
    AssistantMode.SUMMARY -> "Summarize"
}

/**
 * [onSaveSuggestedList] turns a themed list draft into a saved list; it is null where no library can save, which hides that action.
 * A failure thrown by it is shown by the save control, so the caller must not swallow it.
 */
@Composable internal fun LibraryAssistantSheet(books: List<Book>, follows: List<Follow>, onBook: (Book) -> Unit,
    onManageBookLists: (Book) -> Unit, onDismiss: () -> Unit, onSaveSuggestedList: (suspend (String, Set<String>) -> Unit)? = null) {
    val engine = remember { NanoEngine() }
    DisposableEffect(engine) { onDispose { engine.close() } }
    LibraryAssistantSheetContent(books, follows, onBook, onManageBookLists, onDismiss, onSaveSuggestedList, status = engine::status, generate = engine::generate)
}

/** Separate content keeps the model call injectable, so the sheet can be exercised without the native engine. */
@Composable internal fun LibraryAssistantSheetContent(books: List<Book>, follows: List<Follow>, onBook: (Book) -> Unit,
    onManageBookLists: (Book) -> Unit, onDismiss: () -> Unit, onSaveSuggestedList: (suspend (String, Set<String>) -> Unit)? = null,
    status: suspend () -> NanoStatus, generate: suspend (String) -> String?) {
    var modelReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        modelReady = try { status() == NanoStatus.READY }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }
    }
    var mode by remember { mutableStateOf(AssistantMode.RECOMMEND) }
    var query by remember { mutableStateOf("") }
    var seedId by remember { mutableStateOf<String?>(null) }
    var seedSearch by remember { mutableStateOf("") }
    val seed = remember(seedId, books) { seedId?.let { id -> books.firstOrNull { it.id == id } } }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var result by remember { mutableStateOf<AssistantResult?>(null) }
    var seedOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val ready = books.isNotEmpty() && when (mode) {
        AssistantMode.MOOD -> query.isNotBlank()
        AssistantMode.SIMILAR, AssistantMode.SUMMARY -> seed != null
        else -> true
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) job?.cancel() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    fun reset() {
        job?.cancel()
        job = null
        loading = false
        result = null
        failed = false
    }
    fun suggest() {
        if (!ready || loading || result != null) return
        keyboard?.hide()
        val task = mode
        val text = query.trim()
        val useModel = modelReady && task in modelModes
        loading = true
        failed = false
        job = scope.launch {
            try {
                result = withContext(Dispatchers.Default) {
                    LibraryAssistant.suggest(task, books, follows, text, seed) { prompt ->
                        if (useModel) generate(prompt) else null
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            finally { if (job == coroutineContext[Job]) loading = false }
        }
    }
    // These are local filters. Selecting the chip or seed is the entire action.
    val local = mode !in modelModes
    LaunchedEffect(mode, seedId) { if (local && ready) suggest() }
    val scroll = rememberScrollState()
    fun select(option: AssistantMode) {
        if (option == mode) return
        reset()
        mode = option
        query = ""
        seedOpen = false
        seedId = null
        seedSearch = ""
        keyboard?.hide()
        scope.launch { scroll.scrollTo(0) }
    }
    val maximumHeight = (LocalConfiguration.current.screenHeightDp * .85f).dp
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper) {
        SheetSystemBars()
        Column(Modifier.fillMaxWidth().heightIn(max = maximumHeight).verticalScroll(scroll).imePadding()
            .padding(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Suggestions", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                Box {
                    var expanded by remember { mutableStateOf(false) }
                    val secondary = primaryModes.none { it.first == mode }
                    TextButton(onClick = { expanded = true }) {
                        Text(if (secondary) mode.label else "More")
                        Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        for (option in listOf(AssistantMode.RESUME, AssistantMode.MOOD, AssistantMode.SUMMARY)) {
                            if (modelReady || option !in modelOnly) {
                                DropdownMenuItem(text = { Text(option.label) }, onClick = { expanded = false; select(option) })
                            }
                        }
                    }
                }
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close suggestions") }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                primaryModes.forEach { (option, label) ->
                    FilterChip(selected = mode == option, onClick = { select(option) }, label = { Text(label) },
                        shape = RoundedCornerShape(10.dp), border = null,
                        colors = FilterChipDefaults.filterChipColors(containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f),
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer))
                }
            }
            val submit: () -> Unit = { suggest() }
            when (mode) {
                AssistantMode.LIST -> QueryField(query, { reset(); query = it },
                    if (modelReady) "Theme (optional)" else "Keyword (optional)",
                    if (modelReady) "e.g. rainy weekends" else "e.g. space", submit)
                AssistantMode.MOOD -> QueryField(query, { reset(); query = it }, "Your mood", "e.g. cozy and unhurried", submit)
                AssistantMode.SIMILAR, AssistantMode.SUMMARY -> SeedPicker(
                    if (mode == AssistantMode.SIMILAR) "Book to match" else "Book to summarize", seed, seedSearch,
                    books, seedOpen, { seedOpen = it }, { reset(); seedSearch = it; seedId = null }) { book ->
                    if (book.id != seedId) reset()
                    seedId = book.id
                    seedSearch = book.title
                    keyboard?.hide()
                }
                else -> Unit
            }
            if (result == null && (!local || failed)) Button(onClick = submit, enabled = ready && !loading, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                if (loading) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (loading) "Thinking…" else mode.action)
            }
            if (failed) Text("That didn't work. Try again.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            // BookDetailSheet overlays this sheet. Its dismissal reveals the original rows and scroll position.
            result?.let { outcome -> AssistantOutcome(outcome, books, onBook = onBook, onManageBookLists = onManageBookLists,
                // Only a themed list draft becomes a saved list; the result of any other mode has no save control.
                onSaveSuggestedList = onSaveSuggestedList.takeIf { mode == AssistantMode.LIST }) }
        }
    }
}

@Composable private fun QueryField(value: String, onChange: (String) -> Unit, label: String, placeholder: String, onDone: () -> Unit) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp),
        label = { Text(label) }, placeholder = { Text(placeholder) },
        trailingIcon = { if (value.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Rounded.Close, "Clear $label") } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { onDone() }))
}

/** Searches titles and authors; tapping a row is the only way a seed is chosen, and nothing is preselected. */
@Composable private fun SeedPicker(label: String, selected: Book?, search: String, books: List<Book>, expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit, onSearch: (String) -> Unit, onSelect: (Book) -> Unit) {
    val needle = search.trim().lowercase()
    val matches = remember(needle, books) {
        if (needle.isEmpty()) books
        else books.filter { it.title.lowercase().contains(needle) || it.author.lowercase().contains(needle) }
    }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = onExpandedChange) {
        OutlinedTextField(search, onValueChange = { onSearch(it); onExpandedChange(true) }, singleLine = true, shape = RoundedCornerShape(12.dp),
            label = { Text(label) }, placeholder = { Text("Search your library") },
            supportingText = { Text(selected?.author ?: "Choose from your library", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryEditable).fillMaxWidth())
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            if (matches.isEmpty()) Text("No books match \"${search.trim()}\".", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = Muted)
            matches.take(20).forEach { book ->
                DropdownMenuItem(text = {
                    Column {
                        Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(book.author, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }, onClick = { onSelect(book); onExpandedChange(false) },
                    trailingIcon = { if (selected?.id == book.id) Icon(Icons.Rounded.Check, "Selected") })
            }
            if (matches.size > 20) Text("Keep typing to narrow the results.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

/** A preview only: opening a book, managing its lists or saving a themed draft as a list are the listener's explicit actions. */
@Composable private fun AssistantOutcome(result: AssistantResult, books: List<Book>, onBook: (Book) -> Unit, onManageBookLists: (Book) -> Unit,
    onSaveSuggestedList: (suspend (String, Set<String>) -> Unit)?) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
    Text(result.heading, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleLarge)
    val live = result.books.mapNotNull { suggested -> books.firstOrNull { it.id == suggested.id } }
    if (live.isEmpty() && result.books.isNotEmpty()) {
        Text("These books are no longer in your library.", style = MaterialTheme.typography.bodyMedium, color = Muted)
        return
    }
    if (result.detail.isNotBlank()) Text(result.detail, style = MaterialTheme.typography.bodyMedium)
    if (live.isNotEmpty() && onSaveSuggestedList != null) SaveSuggestedList(result.heading, live, onSaveSuggestedList)
    live.forEach { book ->
        Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).clip(RoundedCornerShape(12.dp)).clickable { onBook(book) }.padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Cover(book.title, book.coverUrl, Modifier.size(56.dp))
            Column(Modifier.weight(1f)) {
                Text(book.title, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(book.author, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                result.reasons[book.id]?.let { reason ->
                    Text(reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            IconButton(onClick = { onManageBookLists(book) }) { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add ${book.title} to a list") }
        }
    }
}
