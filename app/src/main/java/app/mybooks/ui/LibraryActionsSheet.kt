package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.material.icons.automirrored.rounded.LibraryBooks
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mybooks.data.Book
import app.mybooks.data.hasAudio
import app.mybooks.sources.discoverySeries

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryActionsSheet(
    selected: LibrarySelection,
    bookActions: @Composable (Book, () -> Unit) -> Unit,
    onManageBookLists: (Book) -> Unit,
    onBrowseSeries: (String, String) -> Unit,
    onLibraryAction: (List<Book>, LibraryAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val book = selected.books.singleOrNull()?.takeUnless { selected.series }
    val actions = LibraryAction.entries.filter { action ->
        when (action) {
            LibraryAction.COVER -> book?.hasAudio == true
            LibraryAction.FINISHED -> selected.books.any { !it.finished }
            LibraryAction.UNREAD -> selected.books.any { it.finished }
            LibraryAction.DELETE_FILES -> selected.books.any(::libraryHasDeletableFiles)
            LibraryAction.REMOVE -> true
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SheetSystemBars()
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 16.dp)) {
            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(selected.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                    fontFamily = FontFamily.Serif, maxLines = 2, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close") }
            }
            if (book != null) {
                DropdownMenuItem(text = { Text("Manage lists") }, modifier = Modifier.fillMaxWidth(),
                    leadingIcon = { Icon(Icons.Rounded.CollectionsBookmark, null) },
                    onClick = { onDismiss(); onManageBookLists(book) })
                discoverySeries(book.series)?.let { series ->
                    val accent = MaterialTheme.colorScheme.primary
                    DropdownMenuItem(text = { Text("Go to series", color = accent) }, modifier = Modifier.fillMaxWidth(),
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.LibraryBooks, null, tint = accent) },
                        trailingIcon = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = accent) },
                        onClick = { onDismiss(); onBrowseSeries(series, book.author) })
                }
            }
            actions.filterNot { it.destructive }.forEach { action ->
                DropdownMenuItem(text = { Text(action.label(selected.series)) }, modifier = Modifier.fillMaxWidth(),
                    leadingIcon = { Icon(action.icon, null) },
                    onClick = { onDismiss(); onLibraryAction(selected.books, action) })
            }
            if (book?.hasAudio == true) bookActions(book, onDismiss)
            HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
            if (selected.series) {
                Text("Applies to all ${selected.books.size} books in this series, including books hidden by filters.",
                    Modifier.padding(horizontal = 12.dp), color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            actions.filter { it.destructive }.forEach { action ->
                val tint = MaterialTheme.colorScheme.error
                DropdownMenuItem(
                    text = {
                        Column(Modifier.padding(vertical = 8.dp)) {
                            Text(action.label(selected.series), color = tint)
                            action.warning(selected.series)?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    leadingIcon = { Icon(action.icon, null, tint = tint) },
                    onClick = { onDismiss(); onLibraryAction(selected.books, action) },
                )
            }
        }
    }
}
