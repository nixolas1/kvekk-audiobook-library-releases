@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mybooks.ui


import app.mybooks.R

import androidx.compose.ui.res.stringResource

import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.sources.*
import app.mybooks.sources.audible.AudibleMarkets
import app.mybooks.sources.audible.AudibleSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private class FilteredCatalog(val request: Int, val source: DiscoverCatalog, val result: DiscoverCatalog)
private data class DiscoverList(val request: Int, val catalog: DiscoverCatalog, val rows: List<DiscoverRow>, val filter: LanguageFilter)

/** A selected topic retains the exact provider references even while the result snapshot changes. */
private data class BrowseChip(val kind: String, val label: String, val refs: List<BrowseTopic> = emptyList(), val evidence: String = "") {
    val key get() = "$kind:${topicKey(label)}"
}

/** Sources that only describe books never take part in choosing where audio comes from. */
internal fun isMetadataOnly(sourceId: String) = sourceId == "goodreads" || sourceId == AudiobookDbSource.ID || sourceId == "org.openlibrary.metadata" || sourceId == app.mybooks.data.PickBooksFeed.STARTER_SOURCE || sourceId == "librarything"

internal fun sourceLabel(sources: List<SourceInfo>, id: String): String = when {
    id == AudibleSource.LIBRARY_SOURCE_ID -> "Audible"
    id == "audiobookbay" -> "ABB"
    id == "no.deichman.libby" -> "Libby"
    id == "org.archive.librivox" -> "LibriVox"
    else -> sources.find { it.id == id }?.name ?: id
}

private fun isAudible(offer: CatalogBook) = offer.sourceId == "audible" || offer.sourceId == AudibleSource.LIBRARY_SOURCE_ID

/**
 * Discover: automatic catalog browse plus search, one row per work, source comparison inside.
 *
 * @param onSignIn root opens that source's sign-in (e.g. "audible").
 * @param onPlay root starts playback of a saved book that has local tracks.
 * @param onCheckAudibleLibrary signed-in listener opened an Audible title we cannot see as owned: root syncs the
 *   Audible library, then downloads it if owned or explains that it must be bought first.
 */
@Composable internal fun DiscoverScreen(
    app: AudiobookApp, sources: List<SourceInfo>, saved: List<Book>, follows: List<Follow>,
    onSave: (CatalogBook) -> Unit, onFollow: (String) -> Unit, onDownload: (CatalogBook) -> Unit,
    onSignIn: (String) -> Unit = {}, onPlay: (Book) -> Unit = {}, onCheckAudibleLibrary: (CatalogBook) -> Unit = {},
    knownCatalog: List<CatalogBook> = emptyList(),
    pickerSession: PickBooksSession = remember { PickBooksSession() },
    loadTopics: suspend () -> BrowseTopicsBatch = app.sources::browseTopics,
    loadExploreMetadata: suspend (List<DiscoveryTarget>) -> List<CatalogBook> = { app.discovery.cached(it).values.flatMap { result -> result.books } },
    loadTopicCatalog: suspend (List<BrowseTopic>, String?, (CatalogSearchBatch) -> Unit) -> CatalogSearchBatch = app.sources::browseTopicRefs,
    requestedSearch: String? = null,
    focusSearchRequest: Int = 0,
    onSearchConsumed: () -> Unit = {},
    searchSession: ExploreSearchSession = rememberExploreSearchSession(),
    active: Boolean = true,
    taste: List<Taste> = emptyList(), onTaste: (CatalogBook, String?) -> Unit = { _, _ -> },
    onBrowseTarget: (DiscoveryTarget) -> Unit = {}, onSimilar: (CatalogBook) -> Unit = {},
    onFollowSeries: (String) -> Unit = {},
    loadCatalog: suspend (String, String?, Boolean, (CatalogSearchBatch) -> Unit) -> CatalogSearchBatch = { term, source, browse, update ->
        if (browse) app.sources.browseAll(term, source, update) else app.sources.searchAll(term, source, update)
    },
) {
    val languageFilter by remember(app) { LanguagePreferences.get(app) }.filter.collectAsStateWithLifecycle()
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var catalogsOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(active) {
        if (!active) pickerSession.endFresh()
    }
    SideEffect { pickerSession.open = pickerOpen }
    DisposableEffect(pickerSession) { onDispose { pickerSession.open = false } }
    val keyboard = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val searchFocus = remember { FocusRequester() }
    var handledFocusRequest by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(focusSearchRequest, pickerOpen) {
        if (focusSearchRequest != handledFocusRequest) {
            if (pickerOpen) { pickerOpen = false; return@LaunchedEffect }
            searchSession.destinationOpen = true
            handledFocusRequest = focusSearchRequest
            listState.scrollToItem(0)
            androidx.compose.runtime.withFrameNanos { }
            searchFocus.requestFocus()
            keyboard?.show()
        }
    }
    val accounts by app.sources.accounts.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    var browseAnchor by rememberSaveable { mutableIntStateOf(0) }
    var browseOffset by rememberSaveable { mutableIntStateOf(0) }
    var browseSource by rememberSaveable { mutableStateOf("") }
    var browseSort by rememberSaveable { mutableStateOf(DiscoverSort.BEST.name) }
    var query by rememberSaveable { mutableStateOf(requestedSearch.orEmpty()) }
    var submitted by rememberSaveable { mutableStateOf(requestedSearch.orEmpty()) }
    var browse by rememberSaveable { mutableStateOf("Topic:fantasy") }
    var selectedLabel by rememberSaveable { mutableStateOf("Fantasy") }
    var selectedKind by rememberSaveable { mutableStateOf("Topic") }
    var selectedRefs by remember { mutableStateOf(emptyList<BrowseTopic>()) }
    var taxonomy by remember { mutableStateOf(emptyList<BrowseTopic>()) }
    var topicFailures by remember { mutableStateOf(emptyMap<String, String>()) }
    var topicsLoading by remember { mutableStateOf(true) }
    var observed by remember { mutableStateOf(emptyList<CatalogBook>()) }
    var cachedMetadata by remember { mutableStateOf(emptyList<CatalogBook>()) }
    LaunchedEffect(sources) {
        topicsLoading = true
        selectedRefs = emptyList()
        try {
            val batch = loadTopics()
            taxonomy = batch.topics; topicFailures = batch.failures
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { taxonomy = emptyList(); topicFailures = mapOf("topics" to "Topics unavailable") }
        finally { topicsLoading = false }
    }
    LaunchedEffect(saved, follows, taste) {
        cachedMetadata = try { loadExploreMetadata(PersonalDiscovery.targets(saved, follows, taste)) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { emptyList() }
    }
    val evidenceBooks = remember(knownCatalog, cachedMetadata, observed, taste) {
        (knownCatalog + cachedMetadata + observed + taste.filter { it.verdict == "liked" }.map { it.book }).distinctBy { it.sourceId to it.id }
    }
    val topicSuggestions by produceState(emptyList<ExploreTopic>(), taxonomy, saved, follows, evidenceBooks) {
        value = withContext(Dispatchers.Default) { ExploreSuggestions.topics(taxonomy, saved, follows, evidenceBooks) }
    }
    val entities by produceState(ExploreEntities(emptyList(), emptyList()), saved, follows, evidenceBooks) {
        value = withContext(Dispatchers.Default) { ExploreSuggestions.entities(saved, follows, evidenceBooks) }
    }
    val browseChips = remember(topicSuggestions, entities) {
        topicSuggestions.map { BrowseChip("Topic", it.label, it.refs, it.evidence) } +
            entities.authors.map { BrowseChip("Author", it) } + entities.series.map { BrowseChip("Series", it) }
    }
    LaunchedEffect(taxonomy, browse, browseChips) {
        if (selectedKind == "Topic") {
            val selected = browseChips.firstOrNull { it.key == browse }
                ?: browseChips.firstOrNull { it.kind == "Topic" }
            if (selected != null) { browse = selected.key; selectedLabel = selected.label; selectedRefs = selected.refs }
            else selectedRefs = emptyList()
        }
    }
    var source by rememberSaveable { mutableStateOf("") }
    var browseKind by rememberSaveable { mutableStateOf("Topic") }
    var tagGroup by rememberSaveable { mutableStateOf("") }
    var sortOpen by remember { mutableStateOf(false) }
    var sortName by rememberSaveable { mutableStateOf(DiscoverSort.BEST.name) }
    var nonce by rememberSaveable { mutableIntStateOf(0) }
    var catalog by remember { mutableStateOf(DiscoverCatalog()) }
    var failures by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var pending by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var detail by remember { mutableStateOf<CatalogGroup?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    LaunchedEffect(requestedSearch) {
        requestedSearch?.let {
            searchSession.destinationOpen = true
            pickerOpen = false
            if (query != it || submitted != it) {
                if (submitted.isBlank()) { browseAnchor = listState.firstVisibleItemIndex; browseOffset = listState.firstVisibleItemScrollOffset; browseSource = source; browseSort = sortName }
                query = it; submitted = it; nonce++
            }
            onSearchConsumed()
        }
    }
    val sort = DiscoverSort.valueOf(sortName)
    val choices = remember(sources) { sources.filter { !isMetadataOnly(it.id) } }
    LaunchedEffect(choices) { if (source.isNotEmpty() && choices.none { it.id == source }) source = "" }

    val chip = BrowseChip(selectedKind, selectedLabel, selectedRefs, browseChips.firstOrNull { it.key == browse }?.evidence.orEmpty())
    val searching = submitted.isNotBlank()
    val term = if (searching) submitted else chip.label
    val hasBrowseSelection = searching || (selectedKind == browseKind && selectedLabel.isNotBlank())

    // One effect owns the request. Any change to term, source or retry cancels the previous search and starts the next one.
    LaunchedEffect(term, source, nonce, searching, chip.kind, chip.refs, hasBrowseSelection, if (searching) false else topicsLoading, sources) {
        val mine = ++generation
        catalog = DiscoverCatalog(); failures = emptyMap(); pending = 0; loading = true
        if (!hasBrowseSelection) { loading = false; return@LaunchedEffect }
        val updates = Channel<CatalogSearchBatch>(Channel.CONFLATED)
        try {
            coroutineScope {
                val collector = launch {
                    updates.receiveAsFlow().collectLatest { batch ->
                        val prepared = withContext(Dispatchers.Default) {
                            prepareDiscoverCatalog(batch.books, sources, term, searching, app.sources::canResolve)
                        }
                        if (mine == generation) { catalog = prepared; failures = batch.failures; pending = batch.pending }
                    }
                }
                try {
                    val final = if (!searching && chip.kind == "Topic" && chip.refs.isNotEmpty()) {
                        loadTopicCatalog(chip.refs, source.takeIf { it.isNotBlank() }) { updates.trySend(it) }
                    } else if (!searching && chip.kind == "Topic") {
                        // Taxonomy and selected-reference effects settle independently. A missing reference
                        // is never permission to turn a topic into a plaintext search, even for one frame.
                        CatalogSearchBatch(emptyList(), if (topicsLoading || taxonomy.isNotEmpty()) emptyMap()
                            else mapOf("topics" to "No source topics available. Use search or retry source topics."), 0)
                    } else loadCatalog(term, source.takeIf { it.isNotBlank() }, false) { updates.trySend(it) }
                    if (mine == generation) observed = (observed + final.books).distinctBy { it.sourceId to it.id }.takeLast(300)
                    updates.send(final.copy(pending = 0))
                    updates.close(); collector.join()
                } finally { updates.close() }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (mine == generation) failures = mapOf("search" to "Search is unavailable. Try again.") }
        finally { if (mine == generation) loading = false }
    }

    var revealOtherLanguages by rememberSaveable(query) { mutableStateOf(false) }
    val displayFilter = if (searching && revealOtherLanguages) LanguageFilter() else languageFilter
    // The language pass (grouping, work keys, ranking) runs off the main thread. Until it finishes, a same-request
    // result stays on screen (batches only grow); a different request shows nothing rather than stale rows.
    val filterRequest = generation
    val filtered by produceState(FilteredCatalog(filterRequest, catalog, DiscoverCatalog()), catalog, displayFilter, sources, term, searching) {
        if (displayFilter.active) {
            val source = catalog
            val result = withContext(Dispatchers.Default) {
                prepareDiscoverCatalog(source.groups.values.toList().filterLanguages(displayFilter).flatMap { it.offers },
                    sources, term, searching, app.sources::canResolve)
            }
            value = FilteredCatalog(filterRequest, source, result)
        }
    }
    val filteredCatalog = when {
        !displayFilter.active -> catalog
        filtered.source === catalog -> filtered.result
        filtered.request == filterRequest -> filtered.result
        else -> DiscoverCatalog()
    }
    val hiddenLanguageCount = (catalog.rows.size - filteredCatalog.rows.size).coerceAtLeast(0)
    val matchingSeries = filteredCatalog.matchingSeries
    var seriesOnly by rememberSaveable(term) { mutableStateOf(false) }
    val seriesBrowse = !searching && chip.kind == "Series" && matchingSeries.isNotEmpty()
    // Sorting and library normalization also stay off the main thread. A cancelled request cannot
    // publish its rows into a newer catalog, even when providers deliver while the list is moving.
    val currentCatalog = filteredCatalog
    val request = generation
    val ordered by produceState(DiscoverList(request, currentCatalog, emptyList(), displayFilter), request, currentCatalog, sort, searching, seriesOnly, seriesBrowse) {
        value = withContext(Dispatchers.Default) {
            DiscoverList(request, currentCatalog, currentCatalog.orderedRows(sort, searching, seriesOnly || seriesBrowse), displayFilter)
        }
    }
    // Keep the previous rows during a same-request update so LazyColumn never briefly empties
    // and loses its anchor. A new search/source or language setting must not display stale rows.
    var topicCovers by rememberSaveable { mutableStateOf(true) }
    val shown = if (ordered.request == request && ordered.filter == displayFilter && currentCatalog.rows.isNotEmpty()) ordered.rows else emptyList()
    val localKeys by produceState(emptySet<String>(), saved) {
        value = withContext(Dispatchers.Default) { discoverLocalWorkKeys(saved) }
    }
    val visibleFailures = remember(failures) { failures.filterKeys { !isMetadataOnly(it) } }
    fun failureName(id: String) = when (id) { "search" -> "Search"; "topics" -> "Topics"; else -> sourceLabel(sources, id) }
    fun canSignIn(id: String, reason: String) = reason == SIGN_IN_REQUIRED && accounts.any { it.sourceId == id }
    val hasSeries = catalog.hasSeries
    LaunchedEffect(hasSeries, loading) { if (!loading && !hasSeries && sort == DiscoverSort.SERIES) sortName = DiscoverSort.BEST.name }

    fun clearSearch() {
        query = ""; submitted = ""; detail = null; searchSession.activeQuery = ""
        // Invalidate queued provider/sort updates immediately, before the replacement browse starts.
        generation++; catalog = DiscoverCatalog(); failures = emptyMap(); pending = 0
        loading = true; nonce++; source = browseSource; sortName = browseSort
        onSearchConsumed()
        scope.launch { listState.scrollToItem(browseAnchor, browseOffset) }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val exploreVisible = active && detail == null
    val latestClearSearch by rememberUpdatedState(::clearSearch)
    DisposableEffect(lifecycle, searchSession, exploreVisible) {
        fun resume() {
            if (exploreVisible && searchSession.resume(SystemClock.elapsedRealtime())) latestClearSearch()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> resume()
                Lifecycle.Event.ON_STOP -> searchSession.leave(SystemClock.elapsedRealtime())
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (exploreVisible && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) resume()
        else searchSession.leave(SystemClock.elapsedRealtime())
        onDispose {
            searchSession.leave(SystemClock.elapsedRealtime())
            lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(submitted) { searchSession.activeQuery = submitted }
    var handledClearRequest by remember { mutableIntStateOf(searchSession.clearRequest) }
    LaunchedEffect(searchSession.clearRequest) { if (searchSession.clearRequest != handledClearRequest) { handledClearRequest = searchSession.clearRequest; clearSearch() } }
    fun exitSearch() {
        keyboard?.hide(); focus.clearFocus()
        clearSearch()
        searchSession.destinationOpen = false
    }
    androidx.activity.compose.BackHandler(enabled = (searchSession.destinationOpen || searching) && detail == null) { exitSearch() }

    fun search() {
        if (!searching) { browseAnchor = listState.firstVisibleItemIndex; browseOffset = listState.firstVisibleItemScrollOffset; browseSource = source; browseSort = sortName }
        searchSession.destinationOpen = true
        keyboard?.hide(); focus.clearFocus(); submitted = query.trim(); nonce++
        scope.launch { listState.scrollToItem(0) }
    }
    fun pickBrowse(item: BrowseChip) { keyboard?.hide(); focus.clearFocus(); query = ""; submitted = ""; browse = item.key; selectedLabel = item.label; selectedKind = item.kind; selectedRefs = item.refs; nonce++ }
    fun pickBrowseKind(kind: String) {
        if (browseKind == kind) return
        browseKind = kind
        // Publish an empty snapshot immediately: old results must not remain visible until the request effect runs.
        generation++; catalog = DiscoverCatalog(); failures = emptyMap(); pending = 0; detail = null
        val eligible = browseChips.filter { it.kind == kind && (kind != "Topic" || source.isBlank() || it.refs.any { ref -> ref.sourceId == source }) }
        val next = eligible.firstOrNull { it.key == browse } ?: eligible.firstOrNull()
        if (next != null) { pickBrowse(next); loading = true }
        else { selectedKind = kind; selectedLabel = ""; selectedRefs = emptyList(); loading = false; nonce++ }
    }

    androidx.activity.compose.BackHandler(enabled = catalogsOpen && !searchSession.destinationOpen && !searching && detail == null) { catalogsOpen = false }
    if (pickerOpen) PickBooksScreen(app, sources, saved, evidenceBooks, taste, pickerSession,
        onOpen = { book -> detail = CatalogGroup(catalogWorkKey(book), book, listOf(book)) }, onBack = { pickerOpen = false }, backEnabled = detail == null,
        follows = follows, onSave = onSave, onBrowse = { pickerOpen = false; catalogsOpen = true },
        onBrowseTarget = { pickerOpen = false; onBrowseTarget(it) },
        loadTopics = loadTopics, loadTopicCatalog = loadTopicCatalog, loadCatalog = loadCatalog)
    else if (!searchSession.destinationOpen && !catalogsOpen && !searching && focusSearchRequest == handledFocusRequest && requestedSearch.isNullOrBlank()) ExploreDialScreen(
        app, sources, saved, follows, taste, remember(evidenceBooks, catalog.groups, languageFilter) { (evidenceBooks + catalog.groups.values.flatMap { it.offers }).filterLanguages(languageFilter) }, loading, uiState = pickerSession.dial,
        loadTopics = loadTopics, loadTopicCatalog = loadTopicCatalog, loadCatalog = loadCatalog,
        onRate = { pickerOpen = true }, onBrowse = { catalogsOpen = true },
        onOpen = { detail = it }, onBrowseTarget = onBrowseTarget)
    else Column(Modifier.fillMaxSize()) {
    if (searchSession.destinationOpen) Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
        OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth().focusRequester(searchFocus), shape = RoundedCornerShape(28.dp),
            leadingIcon = { IconButton(onClick = ::exitSearch, modifier = Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back from search") } },
            placeholder = { Text(stringResource(R.string.ui_search_title_author_or_series_a9bd5c)) }, singleLine = true,
            trailingIcon = { Row {
                if (query.isNotEmpty()) IconButton(onClick = ::clearSearch) { Icon(Icons.Rounded.Close, "Clear search") }
                IconButton(onClick = ::search) { Icon(Icons.Rounded.Search, "Search") }
            } }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { search() }))
    }
    if (!searchSession.destinationOpen && !searching) TextButton(onClick = { catalogsOpen = false }) { Text("Back to recommendations") }
    if (searching || searchSession.destinationOpen) Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = source.isBlank(), onClick = { source = "" }, label = { Text("All sources") })
                choices.forEach { choice -> FilterChip(selected = source == choice.id, onClick = { source = choice.id }, label = { Text(sourceLabel(sources, choice.id)) }) }
            }
            Box {
                AssistChip(onClick = { sortOpen = true }, label = { Text(sort.label) }, trailingIcon = { Icon(Icons.Rounded.ExpandMore, "Sort results", Modifier.size(18.dp)) })
                DropdownMenu(sortOpen, onDismissRequest = { sortOpen = false }) {
                    DiscoverSort.entries.filter { it != DiscoverSort.SERIES || hasSeries }.forEach { option -> DropdownMenuItem(text = { Text(option.label) }, onClick = { sortName = option.name; sortOpen = false }) }
                }
            }
        }
    }
    LazyColumn(modifier = Modifier.weight(1f), state = listState, contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
        if (!searchSession.destinationOpen && !searching) item(key = "search", contentType = "search") { Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth().focusRequester(searchFocus), shape = RoundedCornerShape(12.dp), placeholder = { Text(stringResource(R.string.ui_search_title_author_or_series_a9bd5c)) }, singleLine = true,
                trailingIcon = {
                    Row {
                        if (query.isNotEmpty()) IconButton(onClick = ::clearSearch) { Icon(Icons.Rounded.Close, "Clear search") }
                        IconButton(onClick = ::search) { Icon(Icons.Rounded.Search, "Search") }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { search() }))
            if (choices.size > 1) ChipRow("") {
                FilterChip(selected = source.isBlank(), onClick = { source = "" }, label = { Text(stringResource(R.string.ui_all_sources_08e774)) })
                choices.forEach { s -> FilterChip(selected = source == s.id, onClick = { source = s.id }, label = { Text(sourceLabel(sources, s.id)) }) }
            }
        } }
        if (!searchSession.destinationOpen && !searching) item(key = "browse", contentType = "browse") { Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Topic" to "Tags & genres", "Author" to "Authors", "Series" to "Series").forEach { (kind, title) ->
                    TextButton(onClick = { pickBrowseKind(kind) }) { Text(title, color = if (browseKind == kind) Blue else Muted, fontWeight = if (browseKind == kind) FontWeight.Bold else FontWeight.Normal) }
                }
            }
            val sourceChips = browseChips.filter { it.kind == browseKind && (it.kind != "Topic" || source.isBlank() || it.refs.any { ref -> ref.sourceId == source }) }
            fun group(c: BrowseChip) = when (c.evidence) {
                "From your library and follows" -> "Your tags"
                "Related to your tags" -> "Related tags"
                else -> "Browse more"
            }
            val groups = listOf("Your tags", "Related tags", "Browse more").filter { name -> sourceChips.any { group(it) == name } }
            val shownGroup = tagGroup.takeIf { it in groups } ?: groups.firstOrNull()
            if (browseKind == "Topic" && groups.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                groups.forEach { name -> TextButton(onClick = { tagGroup = name }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                    Text(name, color = if (name == shownGroup) Blue else Muted, fontWeight = if (name == shownGroup) FontWeight.Bold else FontWeight.Normal)
                } }
            }
            val availableChips = if (browseKind == "Topic") sourceChips.filter { group(it) == shownGroup } else sourceChips
            if (browseKind == "Topic" && topicsLoading) Text("Loading source topics…", color = Muted, style = MaterialTheme.typography.bodySmall)
            else if (availableChips.isEmpty()) Text(when (browseKind) {
                "Author" -> "Save a book or follow an author to find authors here."
                "Series" -> "Save a series book or follow a series to find it here."
                else -> "No topics available from this source. Use search or choose All sources."
            }, color = Muted, style = MaterialTheme.typography.bodySmall)
            else Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                availableChips.forEach { c -> FilterChip(selected = browse == c.key, onClick = { pickBrowse(c) }, label = { Text(c.label) }) }
            }
            if (browseKind == "Topic" && !topicsLoading) {
                val explanation = chip.evidence.ifBlank { "Browse source topics" }
                val count = chip.refs.firstOrNull { it.count != null }
                val sourceKinds = chip.refs.map { "${sourceLabel(sources, it.sourceId)} ${it.kind}" }.distinct().joinToString(" · ")
                Text(listOf(explanation, sourceKinds, count?.let { "${it.count} titles at this library" }.orEmpty()).filter(String::isNotBlank).joinToString(" · "),
                    color = Muted, style = MaterialTheme.typography.bodySmall)
                if (topicFailures.isNotEmpty()) TextButton(onClick = { nonce++; scope.launch {
                    topicsLoading = true
                    try { val batch = loadTopics(); taxonomy = batch.topics; topicFailures = batch.failures }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { topicFailures = mapOf("topics" to "Topics unavailable") }
                    finally { topicsLoading = false }
                } }) { Text("Retry unavailable source topics") }
            }
        } }

        if (hasBrowseSelection && (!searchSession.destinationOpen || searching)) {
        item(key = "summary", contentType = "summary") { Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (!searching) Text(chip.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Serif, color = MaterialTheme.colorScheme.onSurface)
                if (!searching && catalog.rows.size > 1 && !seriesOnly && !seriesBrowse) Box {
                    TextButton(onClick = { sortOpen = true }) {
                        Text(if (sort == DiscoverSort.BEST && !searching && chip.kind == "Topic") "Source order" else sort.label)
                        Icon(Icons.Rounded.ExpandMore, "Sort results", Modifier.size(18.dp))
                    }
                    DropdownMenu(sortOpen, onDismissRequest = { sortOpen = false }) {
                        DiscoverSort.entries.filter { it != DiscoverSort.SERIES || hasSeries }.forEach { option ->
                            DropdownMenuItem(text = { Text(if (option == DiscoverSort.BEST && !searching && chip.kind == "Topic") "Source order" else option.label) },
                                onClick = { sortName = option.name; sortOpen = false }, trailingIcon = { if (sort == option) Icon(Icons.Rounded.Check, null) })
                        }
                    }
                }
            }
            if (!searching && chip.kind == "Topic" && shown.isNotEmpty()) TextButton(onClick = { topicCovers = !topicCovers }) { Text(if (topicCovers) "Show list" else "Show covers") }
            if (loading || (!searching && topicsLoading)) Column { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(if (pending > 0) "Searching sources… $pending remaining" else "Searching sources…", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)) }
        } }
        if (searching && hiddenLanguageCount > 0) item(key = "hidden-languages", contentType = "notice") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("$hiddenLanguageCount in other languages hidden", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Muted)
                TextButton(onClick = { revealOtherLanguages = true }) { Text("Show") }
            }
        }
        if (searching && matchingSeries.isNotEmpty()) item(key = "series", contentType = "series") {
            val name = matchingSeries.first()
            val books = filteredCatalog.groups.values.map { it.book }.filter { discoveryName(discoverySeries(it.series).orEmpty()) == discoveryName(name) }
            OutlinedCard(onClick = { onBrowseTarget(DiscoveryTarget("series", name, books.map { it.author }.distinct().singleOrNull())) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { books.take(3).forEach { Cover(it.title, it.coverUrl, Modifier.width(30.dp).height(44.dp)) } }
                    Column(Modifier.weight(1f)) {
                        Text(name, style = MaterialTheme.typography.titleSmall)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Browse ${groupSeriesEditions(books).size} books", style = MaterialTheme.typography.bodySmall)
                            Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp))
                        }
                    }
                    TextButton(onClick = { onFollowSeries(name) }) { Text("Follow") }
                }
            }
        }
        if (!searching) items(visibleFailures.entries.toList(), key = { "failure:${it.key}" }, contentType = { "failure" }) { (id, reason) ->
            val name = failureName(id)
            val signIn = canSignIn(id, reason)
            Row(Modifier.padding(horizontal = 24.dp).fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("$name: $reason", Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.bodySmall)
                if (signIn) TextButton(onClick = { onSignIn(id) }) { Text(stringResource(R.string.ui_sign_in_bfd402)) }
                else if (id == "search") TextButton(onClick = { nonce++ }) { Text(stringResource(R.string.ui_try_again_d8b839)) }
            }
            if (source == id) app.nativeSourceUi[id]?.SearchFailure(chip.label)
        }
        if (!loading && filteredCatalog.rows.isEmpty() && visibleFailures.isEmpty()) item(key = "empty", contentType = "empty") { Text(if (searching) "No matches. Try a shorter title, or choose All sources." else "No results. Choose another topic, author or series, or search.", Modifier.padding(24.dp), color = Muted) }
        if (!searching && chip.kind == "Topic" && topicCovers) coverWall(shown.map { row ->
            CoverWallEntry(row.key, row.title, row.author, row.cover, if (row.key in localKeys) "On device · ${row.sources}" else row.sources)
        }) { key -> detail = ordered.catalog.groups[key] }
        else items(shown, key = { it.key }, contentType = { "book" }) { row ->
            DiscoveryBookRow(row.title, row.seriesLabel, row.author, row.cover,
                if (row.key in localKeys) "On device  ·  ${row.sources}" else row.sources,
                row.meta, release = notableRelease(row.releaseDate), onClick = { detail = ordered.catalog.groups[row.key] })
        }
        if (searching && visibleFailures.isNotEmpty()) item(key = "search-failures", contentType = "failure") {
            val failed = visibleFailures.keys.toList()
            val signIns = failed.filter { canSignIn(it, visibleFailures.getValue(it)) }
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
                Text("Couldn't check: " + failed.joinToString(", ") { failureName(it) }, Modifier.heightIn(min = if (signIns.isNotEmpty() || "search" in failed) 0.dp else 24.dp), color = Muted, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    signIns.forEach { id -> TextButton(onClick = { onSignIn(id) }) { Text(if (signIns.size == 1) stringResource(R.string.ui_sign_in_bfd402) else "Sign in to ${sourceLabel(sources, id)}") } }
                    if ("search" in failed) TextButton(onClick = { nonce++ }) { Text(stringResource(R.string.ui_try_again_d8b839)) }
                }
            }
        }
        if (searching && source.isNotBlank() && source in visibleFailures) item(key = "source-recovery", contentType = "recovery") {
            app.nativeSourceUi[source]?.SearchFailure(submitted)
        }
        }
    }
    }
    detail?.let { group -> DiscoverDetail(app, group, sources, saved, follows, onDismiss = { detail = null }, onSave = onSave, onFollow = onFollow, onDownload = onDownload,
        onSignIn = onSignIn, onPlay = onPlay, onCheckAudibleLibrary = onCheckAudibleLibrary,
        taste = taste, onTaste = onTaste, onFollowSeries = onFollowSeries,
        onBrowseTarget = { detail = null; onBrowseTarget(it) }, onSimilar = { detail = null; onSimilar(it) }) }
}

@Composable private fun ChipRow(label: String, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (label.isNotBlank()) Text(label, color = Muted, style = MaterialTheme.typography.labelMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable internal fun DiscoverDetail(
    app: AudiobookApp, group: CatalogGroup, sources: List<SourceInfo>, saved: List<Book>, follows: List<Follow>, onDismiss: () -> Unit,
    onSave: (CatalogBook) -> Unit, onFollow: (String) -> Unit, onDownload: (CatalogBook) -> Unit,
    onSignIn: (String) -> Unit, onPlay: (Book) -> Unit, onCheckAudibleLibrary: (CatalogBook) -> Unit,
    taste: List<Taste> = emptyList(), onTaste: (CatalogBook, String?) -> Unit = { _, _ -> },
    onFollowSeries: (String) -> Unit = {}, onBrowseTarget: (DiscoveryTarget) -> Unit = {},
    onSimilar: (CatalogBook) -> Unit = {}, onFindSources: ((CatalogBook) -> Unit)? = null,
) {
    var related by remember { mutableStateOf<DiscoveryTarget?>(null) }
    var nested by remember { mutableStateOf<CatalogGroup?>(null) }
    val browse: (DiscoveryTarget) -> Unit = { related = it }
    var selected by remember(group.key) { mutableStateOf(group) }
    val book = selected.book
    val previewScope = rememberCoroutineScope()
    val previewUri = androidx.compose.ui.platform.LocalUriHandler.current
    val interests = remember(app) { InterestedRepository.get(app) }
    val interestedBooks by interests.books.collectAsStateWithLifecycle()
    var ratingOpen by remember { mutableStateOf(false) }
    var interestSaving by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf<String?>(null) }
    val isInterested = interestedBooks.any { catalogWorkKey(it) == catalogWorkKey(book) }
    fun togglePreviewInterest() {
        if (interestSaving) return
        interestSaving = true
        previewScope.launch {
            try { interests.toggle(book); previewError = null }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { previewError = "Interested could not be saved. Try again." }
            finally { interestSaving = false }
        }
    }
    var ratingMetadata by remember(selected.key) { mutableStateOf(book) }
    val local = saved.firstOrNull { it.workKey() == catalogWorkKey(book) }
    val playable = local?.takeIf { it.hasAudio }
    val sourceSelection by app.sources.discoverySelection.collectAsStateWithLifecycle()
    val enabledSources = sources.filter { sourceEnabled(sourceSelection, it.id) }
    fun enabledSource(id: String) = enabledSources.any { detailSourceContains(it.id, id) }
    val primaryNativeUi = app.nativeSourceUi[book.sourceId]?.takeIf { enabledSource(book.sourceId) && it.hasCatalogActions(book) }
    var exactOffers by remember(selected.key) { mutableStateOf(emptyList<CatalogBook>()) }
    BookDetailSheet(onDismiss) {
        key(selected.key) {
            Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val preferredOrder by app.sourceOrder.state.collectAsStateWithLifecycle()
                BookDetailHeader(book, browse, sample = {
                    if (playable == null) BookDetailPreview(ratingMetadata, exactOffers, enabledSources, preferredOrder)
                })
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    BookDetailFacts(listOf("Length" to formatLength(book.durationMs), releaseDateLabel(book.releaseDate) to formatReleaseDate(book.releaseDate)), ratingMetadata)
                }
                if (local?.finished == true) FinishedDisclosure(onMarkUnfinished = {
                    previewScope.launch {
                        try {
                        app.library.setFinished(local.id, false)
                        app.library.dao.book(local.id)?.let { current ->
                            app.nativeSources.playback(current)?.record(NativePlaybackEvent(current.id, current.trackIndex, current.positionMs,
                                finished = false, intent = "unfinished", eventAt = System.currentTimeMillis()))
                        }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { previewError = "Could not update finished status. Try again." }
                    }
                })
                // A work match can point to another recording. Only offer this download for the exact edition.
                val streamUi = if (playable != null && playable.isInCloud &&
                    playable.sourceId == book.sourceId && playable.sourceBookId == book.id) {
                    app.nativeSourceUi[playable.sourceId]?.takeIf {
                        it.streamHeading != null && it.rememberCanPromoteBookDownload(playable)
                    }
                } else null
                if (playable != null) Column(Modifier.fillMaxWidth()) {
                    SavedPlaybackActions(playable, streamUi, onPlay = { onPlay(playable); onDismiss() },
                        onDownload = { onDownload(playable.discoveryBook()) })
                    EnjoyedBookInsight(app, ratingMetadata, local, taste, exactOffers,
                        modifier = Modifier.padding(top = BookDetailSpacing.playbackToEnjoyedInsight))
                } else EnjoyedBookInsight(app, ratingMetadata, local, taste, exactOffers)
                val promoteNativeDownload = playable == null && primaryNativeUi?.rememberCanPromoteCatalogDownload(book, local) == true
                if (promoteNativeDownload && primaryNativeUi != null) {
                    val samplePresent = detailPreviewOffers(ratingMetadata, exactOffers, preferredOrder).any { enabledSource(it.sourceId) }
                    Column(Modifier.padding(top = if (samplePresent) 24.dp else 0.dp)) { primaryNativeUi.CatalogAcquisition(book, local) }
                }
                BookSourcesAndNext(app, selected, enabledSources, saved, targetBook = local,
                    primaryDownloadKey = if (streamUi != null && playable != null) detailDownloadKey(playable.discoveryBook())
                        else detailDownloadKey(book).takeIf { promoteNativeDownload },
                    onDownload = onDownload, onSignIn = onSignIn,
                    onCheckAudibleLibrary = onCheckAudibleLibrary, onBrowseTarget = browse,
                    onOpenBook = { selected = it }, onMetadata = { ratingMetadata = it }, onOffers = { exactOffers = it }, relatedActions = { SimilarBooksAction(book, onSimilar) },
                    personalActions = { DiscoveryBookActions(book, taste, onTaste) },
                    beforeSources = { primaryOffer ->
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (playable == null && primaryOffer != null) {
                                Column(Modifier.padding(top = 24.dp)) {
                                    AudibleBookDownloadAction(app, primaryOffer) { onDownload(primaryOffer) }
                                }
                            }
                        }
                    })
                TextButton(onClick = { ratingOpen = true }) { Text("Rate as finished") }
                Text("Saving to Library helps most. Interested is lighter. Previewing does not affect recommendations.", style = MaterialTheme.typography.bodySmall, color = Muted)
                val sourcePages = listOfNotNull(
                    ProviderLinks.rating(ratingMetadata.goodreadsUrl, "Goodreads")?.takeIf { enabledSource("goodreads") }?.let { "Goodreads" to it },
                    ProviderLinks.rating(ratingMetadata.audibleUrl, "Audible")?.takeIf { enabledSource("audible") }?.let { "Audible" to it },
                    app.sources.sourcePageUrl(book.sourceId, book.sourceUrl)?.takeIf { enabledSource(book.sourceId) }?.let { sourceLabel(sources, book.sourceId) to it },
                ).filter { (_, url) -> url.startsWith("https://") }.distinctBy { it.second }
                if (sourcePages.isNotEmpty()) {
                    Text("Reviews at the source", style = MaterialTheme.typography.titleMedium)
                    Text("Open the book’s source page to find its reader reviews.", style = MaterialTheme.typography.bodySmall, color = Muted)
                    sourcePages.forEach { (name, url) -> TextButton(onClick = { previewUri.openUri(url) }) {
                        Text("Open $name book page"); Spacer(Modifier.width(8.dp)); Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp))
                    } }
                }
                Spacer(Modifier.height(24.dp))
            }
            Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                    HorizontalDivider()
                    previewError?.let { Text(it, Modifier.padding(horizontal = 24.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DetailLibraryButton(saved = local?.takeUnless { it.isReadStatusOnly } != null,
                            onAdd = { onSave(selected.offers.firstOrNull { !isMetadataOnly(it.sourceId) }?.let(selected::displayOffer) ?: book) },
                            modifier = Modifier.weight(1f))
                        val interestModifier = Modifier.heightIn(min = 48.dp).semantics {
                            this.selected = isInterested
                            stateDescription = if (isInterested) "Interested" else "Not interested"
                            contentDescription = if (isInterested) "Remove from Interested" else "Mark interested"
                        }
                        val label: @Composable RowScope.() -> Unit = {
                            Icon(if (isInterested) Icons.Rounded.PlaylistAddCheck else Icons.Rounded.PlaylistAdd, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(4.dp)); Text("Interested")
                        }
                        if (isInterested) FilledTonalButton(onClick = ::togglePreviewInterest, enabled = !interestSaving,
                            modifier = interestModifier, contentPadding = PaddingValues(horizontal = 8.dp), content = label)
                        else TextButton(onClick = ::togglePreviewInterest, enabled = !interestSaving,
                            modifier = interestModifier, contentPadding = PaddingValues(horizontal = 8.dp), content = label)
                    }
                }
            }
            }
        }
    }
    if (ratingOpen) AlertDialog(onDismissRequest = { ratingOpen = false }, title = { Text("Rate as finished") },
        text = { Text(book.title) }, confirmButton = { TextButton(onClick = { previewScope.launch {
            try { app.discovery.rateFinished(book, "liked"); ratingOpen = false; previewError = null }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { previewError = "Your rating could not be saved. Try again."; ratingOpen = false }
        } }) { Text("Liked") } }, dismissButton = { TextButton(onClick = { previewScope.launch {
            try { app.discovery.rateFinished(book, "disliked"); ratingOpen = false; previewError = null }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { previewError = "Your rating could not be saved. Try again."; ratingOpen = false }
        } }) { Text("Disliked") } })
    related?.let { RelatedBooksSheet(app, it, onDismiss = { related = null }, onOpenBook = { nested = it }, onPlay = onPlay) }
    nested?.let { DiscoverDetail(app, it, sources, saved, follows, { nested = null }, onSave, onFollow, onDownload,
        onSignIn, onPlay, onCheckAudibleLibrary, taste, onTaste, onFollowSeries, onBrowseTarget, onSimilar) }
}
