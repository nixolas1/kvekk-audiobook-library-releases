@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.mybooks.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.mybooks.R

@Composable internal fun LibraryTopBar(searchOpen: Boolean, onSearch: () -> Unit, onImport: () -> Unit, listSelector: @Composable () -> Unit = {}) {
    var optionsOpen by remember { mutableStateOf(false) }
    TopAppBar(
        title = {
            Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_kvekk), null, Modifier.size(26.dp))
                Text("Library", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Box(Modifier.weight(1f)) { listSelector() }
            }
        },
        actions = {
            IconButton(onClick = onSearch) { Icon(if (searchOpen) Icons.Rounded.Close else Icons.Rounded.Search,
                if (searchOpen) "Close search" else "Search library") }
            Box {
                IconButton(onClick = { optionsOpen = true }) { Icon(Icons.Rounded.MoreVert, "Library options") }
                DropdownMenu(optionsOpen, onDismissRequest = { optionsOpen = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.ui_import_audio_files_0a8f7b)) },
                        leadingIcon = { Icon(Icons.Rounded.AudioFile, null) }, onClick = { optionsOpen = false; onImport() })
                }
            }
            Spacer(Modifier.width(12.dp))
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
}

@Composable internal fun LibraryFilters(downloads: Boolean, activeDownloads: Int, filter: String,
    onFilter: (String) -> Unit, onDownloads: () -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf("Books", "Downloads", "Saved", "On device", "In cloud", "Not started", "Finished").forEach { label ->
            val value = if (label == "Books") "All" else label
            FilterChip(selected = if (label == "Downloads") downloads else !downloads && filter == value,
                onClick = { if (label == "Downloads") onDownloads() else onFilter(value) },
                label = { Text(if (label == "Downloads" && activeDownloads > 0) "Downloads ($activeDownloads)" else label) },
                shape = RoundedCornerShape(10.dp), border = null,
                colors = FilterChipDefaults.filterChipColors(containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f),
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer))
        }
    }
}

@Composable internal fun LibrarySearch(query: String, onQuery: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focus.requestFocus() }
    OutlinedTextField(query, onQuery, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).focusRequester(focus),
        singleLine = true, shape = RoundedCornerShape(12.dp), placeholder = { Text(stringResource(R.string.ui_search_your_library_9d6262)) },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Rounded.Close, "Clear search") } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }))
}

/** The same title and action rhythm as Library, with catalog search always within reach. */
@Composable internal fun DiscoverTopBar(onSearch: () -> Unit) {
    TopAppBar(
        title = { Text("Discover", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold) },
        actions = {
            IconButton(onClick = onSearch) { Icon(Icons.Rounded.Search, "Search all books") }
            Spacer(Modifier.width(12.dp))
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
}

@Composable internal fun LibrarySortSheet(sort: app.mybooks.data.LibrarySort, descending: Boolean,
    onSort: (app.mybooks.data.LibrarySort) -> Unit, onDirection: (Boolean) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SheetSystemBars()
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
            Text("Sort library", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            app.mybooks.data.LibrarySort.entries.forEach { option ->
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable {
                    onSort(option)
                    // Home has no direction to flip, so selecting it should return straight to the library.
                    if (option == app.mybooks.data.LibrarySort.HOME) onDismiss()
                }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = sort == option, onClick = null)
                    Text(option.label, Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
                    if (sort == option && option != app.mybooks.data.LibrarySort.HOME) TextButton(onClick = { onDirection(!descending) }) {
                        Icon(Icons.Rounded.SwapVert, "Reverse sort direction", Modifier.size(20.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(sort.directionLabel(descending))
                    }
                }
            }
        }
    }
}
