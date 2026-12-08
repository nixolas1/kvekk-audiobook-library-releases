@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import app.mybooks.sources.*
import app.mybooks.sources.soulseek.SoulseekSource
import app.mybooks.sources.audible.AudibleSource
import kotlinx.coroutines.CancellationException

internal fun detailSourceContains(sourceId: String, candidateSource: String) = sourceId == candidateSource ||
    (sourceId == "audible" && candidateSource == AudibleSource.LIBRARY_SOURCE_ID) ||
    (sourceId == "no.deichman.libby" && candidateSource == "libby") // Legacy catalog grouping alias.

/** Manual candidates keep their own recording and work identity, including imperfect matches. */
internal fun sourceResultGroups(sourceId: String, books: List<CatalogBook>, query: String = "", preferredAuthor: String? = null): List<CatalogGroup> =
    SearchRanking.rankAll(query, books.filter { detailSourceContains(sourceId, it.sourceId) }).sortedByDescending { candidate ->
        SearchRanking.score(query, candidate) + if (preferredAuthor != null &&
            SearchRanking.normalize(candidate.author) == SearchRanking.normalize(preferredAuthor)) 150 else 0
    }.distinctBy { it.sourceId to it.id }.map {
        CatalogGroup("source:${it.sourceId}:${it.id}", it, listOf(it))
    }

@Composable internal fun SourceResultsSheet(
    source: SourceInfo, initialQuery: String, preferredAuthor: String? = null, initialBooks: List<CatalogBook>,
    search: suspend (String) -> CatalogSearchBatch, onDismiss: () -> Unit, onOpenBook: (CatalogGroup) -> Unit,
    series: String? = null,
) {
    var query by rememberSaveable(source.id, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initialQuery, TextRange(initialQuery.length)))
    }
    val searchFocus = remember(source.id) { FocusRequester() }
    var fieldFocused by remember(source.id) { mutableStateOf(false) }
    var submitted by rememberSaveable(source.id) { mutableStateOf(initialQuery) }
    var attempt by remember(source.id) { mutableIntStateOf(0) }
    var books by remember(source.id) { mutableStateOf(initialBooks) }
    var loading by remember(source.id) { mutableStateOf(true) }
    var error by remember(source.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(source.id, submitted, attempt) {
        loading = true; error = null
        try {
            val batch = search(submitted)
            books = batch.books
            error = batch.failures[source.id]
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "Source could not be checked. Try searching again." }
        finally { loading = false }
    }
    ModalBottomSheet(modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)), onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper) {
    val focus = LocalFocusManager.current
    val submit: () -> Unit = {
        if (query.text.isNotBlank()) { focus.clearFocus(); books = emptyList(); loading = true; submitted = query.text.trim(); attempt++ }
    }
        SheetSystemBars()
        Column(Modifier.fillMaxHeight()) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(source.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Back to book details") }
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
                // The sheet opens prefilled, so the placeholder cannot name the field for TalkBack.
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().semantics { contentDescription = "Search ${source.name}" }
                    .focusRequester(searchFocus).onFocusChanged {
                    if (it.isFocused && !fieldFocused) query = query.copy(selection = TextRange(query.text.length))
                    fieldFocused = it.isFocused
                }, shape = RoundedCornerShape(28.dp), leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    placeholder = { Text("Search ${source.name}") }, singleLine = true,
                    trailingIcon = { Row {
                        if (query.text.isNotEmpty()) IconButton(onClick = { query = TextFieldValue(""); searchFocus.requestFocus() }) {
                            Icon(Icons.Rounded.Close, "Clear search")
                        }
                        IconButton(enabled = query.text.isNotBlank(), onClick = submit) { Icon(Icons.Rounded.Search, "Search") }
                    } },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { submit() }))
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error) }
            val groups = sourceResultGroups(source.id, books, submitted, preferredAuthor.takeIf { submitted == initialQuery })
            if (groups.isNotEmpty()) Text("Best match", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge)
            LazyColumn {
                items(groups.size, key = { groups[it].key }) { index ->
                    val group = groups[index]
                    val peer = source.id == SoulseekSource.ID
                    val recording = if (peer) formatBytes(group.book.sizeBytes).orEmpty() else group.book.series.orEmpty()
                    BookRow(group.book.title, group.book.author, group.book.coverUrl, recording, meta = if (peer) group.book.availabilityLabel.orEmpty() else "", onClick = { onOpenBook(group) })
                }
                if (!loading && error == null && groups.isEmpty()) item {
                    val suggestions = sourceSearchSuggestions(submitted, preferredAuthor, series)
                    Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("No results for “$submitted”.", style = MaterialTheme.typography.bodyLarge)
                        if (suggestions.isNotEmpty()) {
                            Text("Try a shorter search:", style = MaterialTheme.typography.bodySmall, color = Muted)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                suggestions.forEach { suggestion ->
                                    SuggestionChip(onClick = {
                                        query = TextFieldValue(suggestion, TextRange(suggestion.length)); submit()
                                    }, label = { Text(suggestion) }, icon = { Icon(Icons.Rounded.Search, null, Modifier.size(18.dp)) })
                                }
                            }
                        } else Text("No results. Try a shorter title or the author's name.", style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                }
            }
        }
    }
}
