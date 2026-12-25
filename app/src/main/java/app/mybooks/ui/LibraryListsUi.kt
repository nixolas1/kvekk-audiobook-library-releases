package app.mybooks.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mybooks.data.normalizedLibraryListName
import app.mybooks.data.LibraryList

/** Lists overlap; saving without a list never asks the listener to organize first. */
@Composable internal fun BookListsDialog(
    title: String, lists: List<LibraryList>, selected: Set<String>,
    onDismiss: () -> Unit, onSave: (Set<String>) -> Unit, onCreate: (String) -> Unit,
) {
    var chosen by remember(selected) { mutableStateOf(selected) }
    var creating by remember { mutableStateOf(false) }
    var pendingCreatedName by remember { mutableStateOf<String?>(null) }
    val knownIds = remember { mutableStateOf(lists.map { it.id }.toSet()) }
    LaunchedEffect(lists, pendingCreatedName) {
        val pending = pendingCreatedName
        if (pending != null) {
            val created = lists.firstOrNull {
                it.id !in knownIds.value && it.name.trim().equals(pending.trim(), ignoreCase = true)
            }
            if (created != null) {
                chosen = chosen + created.id
                pendingCreatedName = null
            }
        }
        knownIds.value = lists.map { it.id }.toSet()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Add to list",
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (title.isNotBlank()) {
                    Text(
                        title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "With no list selected, this book stays in Default.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                Spacer(Modifier.height(16.dp))
                if (lists.isEmpty()) {
                    Text(
                        "No custom lists yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Muted,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        lists.forEach { list ->
                            val checked = list.id in chosen
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .toggleable(value = checked, role = Role.Checkbox) { next ->
                                        chosen = if (next) chosen + list.id else chosen - list.id
                                    }
                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Checkbox(checked = checked, onCheckedChange = null)
                                Text(
                                    list.name,
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(4.dp))
                TextButton(
                    onClick = { creating = true },
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Rounded.Add, null)
                    Spacer(Modifier.width(8.dp))
                    Text("New list")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(chosen); onDismiss() }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Done")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Cancel")
            }
        },
    )
    if (creating) LibraryListNameDialog(onDismiss = { creating = false }, onSave = {
        val trimmed = it.trim()
        pendingCreatedName = trimmed
        onCreate(trimmed)
        creating = false
    })
}

@Composable internal fun LibraryListNameDialog(name: String = "", onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var value by remember(name) { mutableStateOf(name) }
    val nameError = runCatching { normalizedLibraryListName(value) }.exceptionOrNull()?.message
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (name.isEmpty()) "New list" else "Rename list") },
        text = { OutlinedTextField(value, onValueChange = { if (it.length <= 80) value = it }, label = { Text("List name") }, singleLine = true, isError = value.isNotEmpty() && nameError != null, supportingText = { if (value.isNotEmpty() && nameError != null) Text(nameError) }) },
        confirmButton = { TextButton(onClick = { onSave(value.trim()) }, enabled = nameError == null) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable internal fun ManageLibraryListsDialog(lists: List<LibraryList>, onDismiss: () -> Unit,
    onCreate: (String) -> Unit, onRename: (String, String) -> Unit, onDelete: (String) -> Unit) {
    var editing by remember { mutableStateOf<LibraryList?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<LibraryList?>(null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Edit lists") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("Deleting a list keeps its books and audio.", style = MaterialTheme.typography.bodyMedium)
            lists.forEach { list -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(list.name, Modifier.weight(1f))
                IconButton(onClick = { editing = list }) { Icon(Icons.Rounded.Edit, "Rename ${list.name}") }
                IconButton(onClick = { deleting = list }) { Icon(Icons.Rounded.DeleteOutline, "Delete ${list.name}") }
            } }
            TextButton(onClick = { creating = true }) { Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(8.dp)); Text("New list") }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } })
    if (creating) LibraryListNameDialog(onDismiss = { creating = false }, onSave = { onCreate(it); creating = false })
    editing?.let { list -> LibraryListNameDialog(list.name, { editing = null }, { onRename(list.id, it); editing = null }) }
    deleting?.let { list -> AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete ${list.name}?") },
        text = { Text("Books and audio stay in your library. Books with no other list return to Default.") },
        confirmButton = { TextButton(onClick = { onDelete(list.id); deleting = null }) { Text("Delete list") } },
        dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun LibraryListSelectorSheet(books: List<app.mybooks.data.Book>, lists: List<LibraryList>,
    memberships: List<app.mybooks.data.LibraryListMembership>, selected: String?, onDismiss: () -> Unit,
    onSelect: (String?) -> Unit, onCreate: (String) -> Unit, onRename: (String, String) -> Unit, onDelete: (String) -> Unit) {
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val counts = remember(books, memberships) {
        val ids = books.mapTo(mutableSetOf()) { it.id }
        memberships.filter { it.bookId in ids }.groupBy { it.listId }.mapValues { (_, members) -> members.map { it.bookId }.distinct().size }
    }
    val defaultCount = remember(books, memberships) {
        val assigned = memberships.mapTo(mutableSetOf()) { it.bookId }
        books.count { it.id !in assigned }
    }
    val maximumHeight = (LocalConfiguration.current.screenHeightDp * .85f).dp
    ModalBottomSheet(onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SheetSystemBars()
        Column(Modifier.fillMaxWidth().heightIn(max = maximumHeight).navigationBarsPadding().padding(horizontal = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Lists", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { editing = true }) { Text("Edit") }
            }
            val choices = listOf(null to "All lists", "default" to "Default") + lists.map { it.id to it.name }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                choices.forEach { (id, name) ->
                    val count = when (id) {
                        null -> books.size
                        "default" -> defaultCount
                        else -> counts[id] ?: 0
                    }
                    ListItem(headlineContent = { Text(name) }, supportingContent = { Text("$count ${if (count == 1) "book" else "books"}") },
                        trailingContent = { if (selected == id) Icon(Icons.Rounded.Check, "Selected") }, colors = ListItemDefaults.colors(containerColor = if (selected == id) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh),
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .16f), RoundedCornerShape(12.dp))
                            .clickable { onSelect(id) })
                }
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { creating = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("library-new-list-action")) {
                Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(8.dp)); Text("New list")
            }
            Spacer(Modifier.height(16.dp))
        }
    }
    if (creating) LibraryListNameDialog(onDismiss = { creating = false }, onSave = { onCreate(it); creating = false })
    if (editing) ManageLibraryListsDialog(lists, { editing = false }, onCreate, onRename, onDelete)
}
