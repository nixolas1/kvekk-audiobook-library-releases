@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mybooks.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mybooks.AudiobookApp
import app.mybooks.sources.PublicShelfBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.net.URI

/** Accept a numeric public ID or a Goodreads profile URL, never arbitrary fetch URLs. */
internal fun goodreadsProfileId(input: String): String? {
    val value = input.trim()
    if (value.matches(Regex("[1-9][0-9]{0,19}"))) return value
    return runCatching {
        val uri = URI(value)
        if (uri.scheme != "https" || uri.host !in setOf("www.goodreads.com", "goodreads.com") || uri.userInfo != null) null
        else Regex("^/user/show/([1-9][0-9]{0,19})(?:[-.][^/]*)?/?$").matchEntire(uri.path)?.groupValues?.get(1)
    }.getOrNull()
}

@Composable internal fun PublicLibrarySheet(app: AudiobookApp, sourceId: String, sourceName: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("public-library-profiles", 0) }
    var profile by rememberSaveable(sourceId) { mutableStateOf(prefs.getString(sourceId, "").orEmpty()) }
    val availableShelves = remember(sourceId) { app.sources.publicShelves(sourceId) }
    var shelf by rememberSaveable(sourceId) { mutableStateOf(availableShelves.firstOrNull { it == "to-read" } ?: availableShelves.firstOrNull().orEmpty()) }
    var books by remember { mutableStateOf<List<PublicShelfBook>>(emptyList()) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun reset() { books = emptyList(); selected = emptySet(); status = null }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Paper, modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        SheetSystemBars()
        PublicLibraryContent(sourceName, profile, shelf, books, selected, busy, status,
            onProfile = { profile = it; reset() }, onShelf = { shelf = it; reset() },
            onSelection = { selected = it }, onDismiss = onDismiss, availableShelves = availableShelves,
            onOpenGoodreads = if (sourceId == "goodreads") {
                {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.goodreads.com/user/sign_in")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, "No browser found. Open goodreads.com in a browser, then paste your profile URL.", Toast.LENGTH_LONG).show()
                    }
                }
            } else null,
            onFetch = {
                val id = goodreadsProfileId(profile)
                if (id == null) status = "Enter your Goodreads profile URL or numeric user ID."
                else scope.launch {
                    busy = true; reset()
                    try {
                        var loaded = 0
                        val result = app.sources.publicShelf(sourceId, id, shelf) { page ->
                            loaded += page.size; status = "Loaded $loaded books…"
                        }
                        books = result.books; selected = books.map { it.book.id }.toSet()
                        prefs.edit().putString(sourceId, id).apply()
                        status = if (!result.complete) "Shelf incomplete: ${books.size} books loaded. ${result.message.orEmpty()}"
                            else if (books.isEmpty()) "No books returned. Check the profile ID and that this shelf is public."
                            else "${books.size} books loaded. Choose which to add."
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { status = "Couldn’t load this shelf. Check that the profile is public and try again." }
                    finally { busy = false }
                }
            }, onImport = {
                scope.launch {
                    busy = true
                    try {
                        val result = app.library.importPublicShelf(books.filter { it.book.id in selected })
                        status = "Added ${result.added} books · ${result.alreadyPresent} already in your library"
                        selected = emptySet()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { status = "Import failed. Your existing library is unchanged. Try again." }
                    finally { busy = false }
                }
            })
    }
}

@Composable internal fun PublicLibraryContent(
    sourceName: String, profile: String, shelf: String, books: List<PublicShelfBook>, selected: Set<String>,
    busy: Boolean, status: String?, onProfile: (String) -> Unit, onShelf: (String) -> Unit,
    onSelection: (Set<String>) -> Unit, onDismiss: () -> Unit, onFetch: () -> Unit, onImport: () -> Unit,
    availableShelves: List<String> = listOf("to-read", "currently-reading", "read"),
    onOpenGoodreads: (() -> Unit)? = null,
) {
    Column(Modifier.fillMaxHeight().padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$sourceName library", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close library import") }
        }
        Text("Import books from your public shelves. Audio and listening progress stay as they are.", style = MaterialTheme.typography.bodyMedium, color = Muted)
        OutlinedTextField(profile, onProfile, enabled = !busy, label = { Text("Profile URL or user ID") },
            supportingText = { Text("Public profiles only · No password needed") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (onOpenGoodreads != null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Sign in, open your profile, then copy its URL here.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Muted)
            TextButton(onClick = onOpenGoodreads, enabled = !busy) { Text("Open Goodreads") }
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            availableShelves.forEach { id ->
                val label = when (id) { "to-read" -> "Want to read"; "currently-reading" -> "Reading"; "read" -> "Read"; else -> id.replace('-', ' ') }
                FilterChip(selected = shelf == id, onClick = { onShelf(id) }, enabled = !busy, label = { Text(label) },
                    leadingIcon = if (shelf == id) { { Icon(Icons.Rounded.Check, null, Modifier.size(18.dp)) } } else null)
            }
        }
        OutlinedButton(onClick = onFetch, enabled = !busy && profile.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Working…" else "Load shelf") }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        status?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium) }
        if (books.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${selected.size} selected", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                TextButton(onClick = { onSelection(if (selected.size == books.size) emptySet() else books.map { it.book.id }.toSet()) }, enabled = !busy) {
                    Text(if (selected.size == books.size) "Clear selection" else "Select all")
                }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(books, key = { it.book.id }) { item ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).toggleable(
                        value = item.book.id in selected, enabled = !busy, role = Role.Checkbox,
                        onValueChange = { checked -> onSelection(if (checked) selected + item.book.id else selected - item.book.id) },
                    ).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(item.book.id in selected, enabled = !busy, onCheckedChange = null,
                            modifier = Modifier.padding(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(item.book.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(item.book.author, color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            if (shelf == "read") Text("New books from Read will be marked finished. Existing books keep their status.", color = Muted, style = MaterialTheme.typography.bodySmall)
            Button(onClick = onImport, enabled = !busy && selected.isNotEmpty(), modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) { Text("Import ${selected.size} books") }
        } else Spacer(Modifier.weight(1f))
    }
}
