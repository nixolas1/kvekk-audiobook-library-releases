@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.BuildConfig
import app.mybooks.data.Book
import app.mybooks.sources.audiobookshelf.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Server browsing lives with source management; adding a book is always an explicit action. */
@Composable internal fun AudiobookshelfConnectionScreen(repository: AudiobookshelfRepository,
    onPlay: (Book) -> Unit, onDownload: (Book) -> Unit, activeBookId: String? = null,
    scaffoldPadding: PaddingValues = PaddingValues(0.dp)) {
    val state by repository.state.collectAsStateWithLifecycle()
    val localBooks by repository.localBooks.collectAsStateWithLifecycle(emptyList())
    val connection = state.connection
    val scopedBookIds = state.mappings.filter { it.connectionId == connection?.id && it.accountId == connection?.accountId }.map { it.bookId }.toSet()
    val pendingForAccount = state.pending.filter { it.bookId in scopedBookIds }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val usernameFocus = remember { FocusRequester() }
    val secretFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var endpoint by remember { mutableStateOf(connection?.endpoint.orEmpty()) }
    var username by remember { mutableStateOf(connection?.username.orEmpty()) }
    // Passwords deliberately do not enter saved-instance state.
    var password by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var advanced by remember { mutableStateOf(false) }
    var allowHttp by remember(endpoint) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var libraries by remember { mutableStateOf<List<AudiobookshelfLibrary>>(emptyList()) }
    var page by remember { mutableStateOf<AudiobookshelfPage?>(null) }
    var query by remember { mutableStateOf("") }
    var appliedQuery by remember { mutableStateOf("") }
    var importAll by remember { mutableStateOf(false) }
    var libraryMenu by remember { mutableStateOf(false) }
    fun run(action: suspend () -> Unit) { scope.launch {
        busy = true; error = null; notice = null
        try { action() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "The server could not be reached. Check the connection and retry." }
        finally { busy = false }
    } }
    LaunchedEffect(connection?.id, connection?.connected, connection?.libraryId) {
        if (connection?.connected == true) {
            busy = true
            try { libraries = repository.libraries(); page = if (connection.libraryId != null) repository.browse() else null }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "Refresh to retry the server connection." }
            finally { busy = false }
        } else { libraries = emptyList(); page = null }
    }
    fun searchLibrary() { run { page = repository.browse(query = query); appliedQuery = query } }
    val canConnect = !busy && endpoint.isNotBlank() && (if (advanced) apiKey.isNotBlank() else username.isNotBlank())
    fun connect() {
        if (!canConnect) return
        if (endpoint.trim().any { it.isWhitespace() }) {
            error = "Remove spaces from the server URL, then connect again."
            scope.launch { listState.animateScrollToItem(0) }
            return
        }
        keyboard?.hide()
        run { repository.connect(endpoint, username, password, if (advanced) apiKey else "", allowHttp); password = ""; apiKey = "" }
    }
    fun focusNext(secret: Boolean) { scope.launch {
        val offset = (if (error == null) 0 else 1) + (if (repository.recoveryNotice == null) 0 else 1)
        listState.animateScrollToItem(offset + if (secret) 3 else 2)
        if (secret) secretFocus.requestFocus() else usernameFocus.requestFocus()
    } }
    // Scaffold already reserved its bar/system padding; consume it before applying the remaining IME inset.
    Column(Modifier.fillMaxSize().consumeWindowInsets(scaffoldPadding).imePadding()) {
    LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        repository.recoveryNotice?.let { item { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) } }
        if (connection?.connected != true) {
            item { Text("Connect your personal server, browse its books, and choose what to add to your Library.", color = Muted) }
            item { OutlinedTextField(endpoint, { endpoint = it }, label = { Text("Server URL") }, placeholder = { Text("https://server.example/audiobookshelf/") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { focusNext(advanced) }), singleLine = true, modifier = Modifier.fillMaxWidth()) }
            if (!advanced) {
                item { OutlinedTextField(username, { username = it }, label = { Text("Username") },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusNext(true) }), singleLine = true, modifier = Modifier.fillMaxWidth().focusRequester(usernameFocus)) }
                item { OutlinedTextField(password, { password = it }, label = { Text("Password") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { connect() }), singleLine = true, modifier = Modifier.fillMaxWidth().focusRequester(secretFocus)) }
            }
            item { TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Use username and password" else "Use an API key instead") } }
            if (advanced) item { OutlinedTextField(apiKey, { apiKey = it }, label = { Text("API key") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { connect() }), singleLine = true, modifier = Modifier.fillMaxWidth().focusRequester(secretFocus)) }
            if (BuildConfig.DEBUG && endpoint.startsWith("http:")) item {
                Row { Checkbox(allowHttp, { allowHttp = it }); Text("Allow this development HTTP connection. Credentials travel unencrypted; this build must also allow the exact host.", style = MaterialTheme.typography.bodySmall) }
            }
        } else {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Connection", style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif)
                    Text(connection.username, style = MaterialTheme.typography.titleMedium)
                    Text(connection.endpoint.removePrefix("https://").removePrefix("http://").trimEnd('/'),
                        color = Muted, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { run { libraries = repository.libraries(); page = connection.libraryId?.let { repository.browse() } } }, enabled = !busy) {
                            Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Refresh")
                        }
                        TextButton(onClick = { run { repository.disconnect() } }, enabled = !busy) {
                            Icon(Icons.Rounded.Logout, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Disconnect")
                        }
                    }
                }
            }
            item { HorizontalDivider(Modifier.padding(vertical = 4.dp)) }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Listening progress", style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (pendingForAccount.isEmpty()) "No changes waiting to sync" else
                            "${pendingForAccount.size} ${if (pendingForAccount.size == 1) "book" else "books"} waiting to sync",
                            Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.bodyMedium)
                        FilledTonalButton(onClick = { run { repository.syncNow(); notice = "Progress checked" } }, enabled = !busy) {
                            Icon(Icons.Rounded.Sync, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Sync progress")
                        }
                    }
                }
            }
            items(pendingForAccount.filter { it.conflict != null }, key = { "conflict:${it.bookId}" }) { pending ->
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(localBooks.firstOrNull { it.id == pending.bookId }?.title ?: "Audiobookshelf book",
                            style = MaterialTheme.typography.titleMedium)
                        Text("Choose a listening position", style = MaterialTheme.typography.bodyMedium)
                        AudiobookshelfProgressRow("This phone", pending.position)
                        AudiobookshelfProgressRow("Server", pending.conflict ?: AudiobookshelfPosition(0, false))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = { run { repository.resolveConflict(pending.bookId, true); repository.syncNow() } }, enabled = !busy) {
                                Icon(Icons.Rounded.PhoneAndroid, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Use phone")
                            }
                            OutlinedButton(onClick = { run { repository.resolveConflict(pending.bookId, false) } }, enabled = !busy && activeBookId != pending.bookId) {
                                Icon(Icons.Rounded.CloudDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Use server")
                            }
                        }
                        Text(if (activeBookId == pending.bookId) "Pause this book to use server progress." else
                            "Sync waits for your choice. You can keep listening.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (state.uploads.any { it.connectionId == connection.id && it.accountId == connection.accountId }) item {
                Text("Uploads", style = MaterialTheme.typography.titleMedium)
            }
            items(state.uploads.filter { it.connectionId == connection.id && it.accountId == connection.accountId }, key = { "upload:${it.connectionId}:${it.accountId}:${it.libraryId}:${it.bookId}" }) { receipt ->
                Text("${receipt.title}: ${if (receipt.status == "accepted") "files accepted; waiting for server scanning" else "upload response uncertain; check server before retrying"}", style = MaterialTheme.typography.bodySmall)
            }
            item { HorizontalDivider(Modifier.padding(vertical = 4.dp)) }
            item { Text("Browse books", style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif) }
            item {
                ExposedDropdownMenuBox(expanded = libraryMenu, onExpandedChange = { if (!busy) libraryMenu = !libraryMenu }) {
                    OutlinedTextField(value = connection.libraryName ?: "Choose a library", onValueChange = {}, readOnly = true,
                        label = { Text("Library") }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(libraryMenu) },
                        modifier = Modifier.menuAnchor().fillMaxWidth(), enabled = !busy)
                    ExposedDropdownMenu(expanded = libraryMenu, onDismissRequest = { libraryMenu = false }) {
                        libraries.forEach { library -> DropdownMenuItem(text = { Text(library.name) },
                            leadingIcon = { Icon(if (library.id == connection.libraryId) Icons.Rounded.Check else Icons.Rounded.LibraryBooks, null) },
                            onClick = { libraryMenu = false; run { query = ""; appliedQuery = ""; repository.selectLibrary(library) } }) }
                    }
                }
            }
            if (libraries.isEmpty() && !busy && error == null) item { Text("No book libraries available. Ask the server owner to grant this account access.") }
            if (connection.libraryId != null) {
                item { OutlinedTextField(query, { query = it }, label = { Text("Search this library") }, singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, null) }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { searchLibrary() }), modifier = Modifier.fillMaxWidth()) }
                item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = ::searchLibrary, enabled = !busy) { Text("Search") }
                    if (query.isNotBlank()) TextButton(onClick = { query = ""; run { page = repository.browse(); appliedQuery = "" } }, enabled = !busy) { Text("Show all books") }
                } }
                page?.let { result ->
                    if (result.total == 0 && !busy && error == null) item {
                        Text(if (appliedQuery.isBlank()) "No books on this server yet" else "No books match this search", style = MaterialTheme.typography.titleMedium)
                        Text(if (appliedQuery.isBlank()) "Add audiobook files to your Audiobookshelf library, then refresh here." else "Try a different title or author.", color = Muted)
                    }
                    if (result.total > 0) item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("${result.total} ${if (result.total == 1) "book" else "books"} · page ${result.page + 1}", color = Muted, style = MaterialTheme.typography.bodySmall)
                            if (appliedQuery.isBlank()) {
                                Button(onClick = { importAll = true }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                    Icon(Icons.Rounded.PlaylistAdd, null); Spacer(Modifier.width(8.dp)); Text("Import all books (${result.total})")
                                }
                                Text("Adds books to Library. Download audio when you need it.", color = Muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    items(result.items, key = { "book:${it.id}" }) { item ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            AudiobookshelfBrowseCover(repository, item, connection.id, Modifier.width(56.dp).height(80.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                Text(item.author, color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val mapping = state.mappings.firstOrNull { it.connectionId == connection.id && it.accountId == connection.accountId && it.libraryId == item.libraryId && it.itemId == item.id && localBooks.any { book -> book.id == it.bookId } }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { run { repository.importItem(item); notice = "Added to Library" } }, enabled = !busy && mapping == null,
                                        contentPadding = PaddingValues(horizontal = 8.dp)) {
                                        Icon(if (mapping == null) Icons.Rounded.Add else Icons.Rounded.Check, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(if (mapping == null) "Add" else "In Library")
                                    }
                                    TextButton(onClick = { run { onPlay(repository.importItem(item)) } }, enabled = !busy, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Play")
                                    }
                                    TextButton(onClick = { run { onDownload(repository.importItem(item)) } }, enabled = !busy, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                        Icon(Icons.Rounded.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Download")
                                    }
                                }
                            }
                        }
                        HorizontalDivider(Modifier.padding(top = 12.dp))
                    }
                    item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (result.page > 0) TextButton(onClick = { run { page = repository.browse(result.page - 1, appliedQuery) } }, enabled = !busy) { Text("Previous") }
                        if ((result.page + 1) * result.limit < result.total) TextButton(onClick = { run { page = repository.browse(result.page + 1, appliedQuery) } }, enabled = !busy) { Text("Next") }
                    } }
                }
            }
        }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        notice?.let { item { Text(it, color = MaterialTheme.colorScheme.primary) } }
    }
    if (connection?.connected != true) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Button(onClick = ::connect, enabled = canConnect,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.Link, null); Spacer(Modifier.width(8.dp)); Text("Connect")
            }
        }
    }
    }
    if (importAll) AlertDialog(onDismissRequest = { importAll = false }, title = { Text("Import ${page?.total ?: 0} books?") },
        text = { Text("Add book records to your Library. Audio stays on the server until you choose Download.") },
        confirmButton = { TextButton(onClick = { importAll = false; run {
            val count = repository.importSelectedLibrary()
            notice = "Imported $count books"
        } }) { Text("Import books") } }, dismissButton = { TextButton(onClick = { importAll = false }) { Text("Cancel") } })
}

@Composable private fun AudiobookshelfProgressRow(label: String, position: AudiobookshelfPosition) {
    val seconds = position.positionMs.coerceAtLeast(0) / 1000
    val clock = if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
        else "%d:%02d".format(seconds / 60, seconds % 60)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.bodyMedium)
        Text(if (position.finished) "$clock · Finished" else clock, fontWeight = FontWeight.Medium,
            style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable private fun AudiobookshelfBrowseCover(repository: AudiobookshelfRepository, item: AudiobookshelfItem,
    connectionId: String, modifier: Modifier = Modifier) {
    val model = remember(item.id, connectionId, item.coverPath) {
        repository.coverReference(item, connectionId)
    }
    Cover(item.title, model, modifier)
}
