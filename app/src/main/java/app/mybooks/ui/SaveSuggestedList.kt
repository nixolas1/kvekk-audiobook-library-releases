package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mybooks.data.Book
import app.mybooks.data.normalizedLibraryListName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** A nonempty suggested list stays a preview until the listener reviews its picks; a different draft starts over. */
@Composable internal fun SaveSuggestedList(suggestedName: String, books: List<Book>, onSave: suspend (String, Set<String>) -> Unit) {
    val ids = books.map { it.id }
    var open by remember(suggestedName, ids) { mutableStateOf(false) }
    var saved by remember(suggestedName, ids) { mutableStateOf<String?>(null) }
    val name = saved
    if (name == null) {
        TextButton(onClick = { open = true }) { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null); Spacer(Modifier.width(8.dp)); Text("Save list") }
    } else {
        // Keeps the action's footprint so the results below do not jump once the list is saved.
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Check, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text("Saved \"$name\"", style = MaterialTheme.typography.bodyMedium, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (open) SaveSuggestedListDialog(suggestedName, books, onDismiss = { open = false }, onSaved = { saved = it; open = false }, onSave = onSave)
}

/** Nothing reaches [onSave] before Save; a failed save keeps the review as it was so it can be retried. */
@Composable private fun SaveSuggestedListDialog(suggestedName: String, books: List<Book>, onDismiss: () -> Unit,
    onSaved: (String) -> Unit, onSave: suspend (String, Set<String>) -> Unit) {
    var name by remember { mutableStateOf(suggestedName) }
    var chosen by remember { mutableStateOf(books.map { it.id }.toSet()) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val nameError = runCatching { normalizedLibraryListName(name) }.exceptionOrNull()?.message
    fun save() {
        val listName = name.trim()
        if (saving || chosen.isEmpty() || runCatching { normalizedLibraryListName(listName) }.isFailure) return
        saving = true; failed = false
        scope.launch {
            try { onSave(listName, chosen); onSaved(listName) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            finally { saving = false }
        }
    }
    AlertDialog(onDismissRequest = { if (!saving) onDismiss() }, title = { Text("Save list") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (failed) Text("The list couldn't be saved. Try again.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            OutlinedTextField(name, onValueChange = { if (it.length <= 80) name = it }, Modifier.fillMaxWidth(), enabled = !saving, label = { Text("List name") }, singleLine = true,
                isError = name.isNotEmpty() && nameError != null, supportingText = { if (name.isNotEmpty() && nameError != null) Text(nameError) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }))
            Text("${chosen.size} ${if (chosen.size == 1) "book" else "books"} selected", style = MaterialTheme.typography.bodySmall, color = Muted)
            books.forEach { book ->
                val checked = book.id in chosen
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(checked, enabled = !saving, role = Role.Checkbox) {
                    chosen = if (checked) chosen - book.id else chosen + book.id
                }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked, onCheckedChange = null, enabled = !saving)
                    Column {
                        Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(book.author, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = { save() }, enabled = !saving && nameError == null && chosen.isNotEmpty()) { Text(if (saving) "Saving…" else "Save") } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text("Cancel") } })
}
