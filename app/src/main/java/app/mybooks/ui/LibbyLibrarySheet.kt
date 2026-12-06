@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.mybooks.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import app.mybooks.sources.libby.LibbyLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable internal fun LibbyLibrarySheet(
    selected: LibbyLibrary,
    search: suspend (String) -> List<LibbyLibrary>,
    onSelect: suspend (LibbyLibrary) -> Unit,
    onDismiss: () -> Unit,
) {
    LibbyLibrarySheetContent(
        multiMode = false,
        libraries = listOf(selected),
        connectedLibraryKeys = emptySet(),
        search = search,
        onPick = onSelect,
        onRemove = {},
        onDismiss = onDismiss,
    )
}

@Composable internal fun LibbyLibrarySheet(
    libraries: List<LibbyLibrary>,
    connectedLibraryKeys: Set<String> = emptySet(),
    search: suspend (String) -> List<LibbyLibrary>,
    onAdd: suspend (LibbyLibrary) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    LibbyLibrarySheetContent(
        multiMode = true,
        libraries = libraries,
        connectedLibraryKeys = connectedLibraryKeys,
        search = search,
        onPick = onAdd,
        onRemove = onRemove,
        onDismiss = onDismiss,
    )
}

@Composable private fun LibbyLibrarySheetContent(
    multiMode: Boolean,
    libraries: List<LibbyLibrary>,
    connectedLibraryKeys: Set<String>,
    search: suspend (String) -> List<LibbyLibrary>,
    onPick: suspend (LibbyLibrary) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val activeLibraries = remember(libraries) { libraries.distinctBy { it.key } }
    val activeKeys = remember(activeLibraries) { activeLibraries.map { it.key }.toSet() }
    val selected = activeLibraries.firstOrNull() ?: LibbyLibrary.DEICHMAN
    var query by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    var results by remember { mutableStateOf(emptyList<LibbyLibrary>()) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var selectionFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val choose: (LibbyLibrary) -> Unit = { library ->
        if (!selecting) scope.launch {
            selecting = true; selectionFailed = false
            try { onPick(library) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { selectionFailed = true }
            finally { selecting = false }
        }
    }
    LaunchedEffect(submitted, attempt) {
        if (submitted.isBlank()) return@LaunchedEffect
        loading = true
        failed = false
        try {
            results = search(submitted).distinctBy { it.key }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }
    ModalBottomSheet(modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Paper,
    ) {
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val submit: () -> Unit = {
            if (query.isNotBlank() && !selecting) {
                focus.clearFocus()
                keyboard?.hide()
                results = emptyList()
                failed = false
                loading = true
                submitted = query.trim()
                attempt++
            }
        }
        SheetSystemBars()
        Column(Modifier.fillMaxHeight().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (multiMode) "Manage libraries" else "Choose a library", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close library picker") }
            }
            if (!multiMode) {
                Text("Current library: ${selected.name}", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodyMedium)
                Text("Choose a library to browse. Connect Libby to download and listen to your loans in Kvekk.", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = Muted)
                LibrarySearchBar(query, onQueryChange = { query = it }, selecting = selecting, onSubmit = submit)
            } else {
                Text("Browse and compare audiobook availability across your libraries.", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            if (loading || selecting) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (selecting) Text(if (multiMode) "Adding library…" else "Selecting library…", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = Muted)
            if (selectionFailed) Text(if (multiMode) "This library could not be added. Try again." else "This library could not be selected. Try again.", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error)
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
                if (multiMode) {
                    if (activeLibraries.isNotEmpty()) {
                        item(key = "your-libraries-header") {
                            Text("Your libraries", Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall)
                        }
                        items(activeLibraries, key = { "active:${it.key}" }) { library ->
                            Row(
                                Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(library.name, style = MaterialTheme.typography.bodyLarge)
                                    if (library.location.isNotBlank()) Text(library.location, style = MaterialTheme.typography.bodySmall, color = Muted)
                                    if (library.key in connectedLibraryKeys) {
                                        Text("Connected card", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                if (activeLibraries.size > 1) {
                                    IconButton(enabled = !selecting, onClick = { onRemove(library.key) }) {
                                        Icon(Icons.Rounded.Close, "Remove ${library.name}")
                                    }
                                }
                            }
                        }
                    }
                    item(key = "add-library-search") {
                        Column {
                            HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                            Text("Add a library", Modifier.padding(horizontal = 24.dp, vertical = 4.dp), style = MaterialTheme.typography.titleSmall)
                            LibrarySearchBar(query, onQueryChange = { query = it }, selecting = selecting, onSubmit = submit)
                        }
                    }
                }
                librarySearchResults(
                    multiMode = multiMode,
                    selectedKey = selected.key,
                    activeKeys = activeKeys,
                    results = results,
                    loading = loading,
                    failed = failed,
                    submitted = submitted,
                    selecting = selecting,
                    onRetry = { failed = false; loading = true; attempt++ },
                    onChoose = choose,
                )
            }
        }
    }
}

@Composable private fun LibrarySearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    selecting: Boolean,
    onSubmit: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.weight(1f),
            label = { Text("Library name or city") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
        )
        TextButton(enabled = query.isNotBlank() && !selecting, onClick = onSubmit) { Text("Search") }
    }
}

private fun LazyListScope.librarySearchResults(
    multiMode: Boolean,
    selectedKey: String,
    activeKeys: Set<String>,
    results: List<LibbyLibrary>,
    loading: Boolean,
    failed: Boolean,
    submitted: String,
    selecting: Boolean,
    onRetry: () -> Unit,
    onChoose: (LibbyLibrary) -> Unit,
) {
    when {
        loading -> item { Text("Searching libraries…", Modifier.padding(24.dp), color = Muted) }
        failed -> item {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) {
                Text("Libraries could not be loaded. Try again.", color = MaterialTheme.colorScheme.error)
                TextButton(onClick = onRetry) { Text("Retry") }
            }
        }
        submitted.isBlank() -> item { Text("Search for your library by name or city.", Modifier.padding(24.dp), color = Muted) }
        results.isEmpty() -> item { Text("No libraries found. Try another name or nearby city.", Modifier.padding(24.dp), color = Muted) }
        else -> items(results, key = { if (multiMode) "result:${it.key}" else it.key }) { library ->
            if (!multiMode) {
                Row(
                    Modifier.fillMaxWidth()
                        .selectable(selected = library.key == selectedKey, role = Role.RadioButton, enabled = !selecting, onClick = { onChoose(library) })
                        .padding(horizontal = 24.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = library.key == selectedKey, onClick = null)
                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                        Text(library.name, style = MaterialTheme.typography.bodyLarge)
                        if (library.location.isNotBlank()) Text(library.location, style = MaterialTheme.typography.bodySmall, color = Muted)
                        if (library.key == selectedKey) Text("Current library", style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                }
            } else {
                val added = library.key in activeKeys
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = !selecting && !added, role = Role.Button, onClick = { onChoose(library) })
                        .padding(horizontal = 24.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(library.name, style = MaterialTheme.typography.bodyLarge)
                        if (library.location.isNotBlank()) Text(library.location, style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    if (added) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = Muted)
                            Text("Added", style = MaterialTheme.typography.labelMedium, color = Muted)
                        }
                    }
                }
            }
        }
    }
}
