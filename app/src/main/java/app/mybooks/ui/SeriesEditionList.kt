package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mybooks.sources.*

/** Editions are raw recordings: no duration, narrator, size or language crosses edition boundaries. */
@Composable internal fun SeriesEditionList(books: List<CatalogBook>, modifier: Modifier = Modifier, onOpenBook: (CatalogGroup) -> Unit) {
    val groups = remember(books) { groupSeriesEditions(books) }
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    LazyColumn(modifier, contentPadding = PaddingValues(bottom = 24.dp)) {
        items(groups, key = { it.key }) { group ->
            Column {
                SeriesEditionRow(group.preferred, onOpenBook, editionCount = group.editions.size, expanded = group.key in expanded,
                    onToggleEditions = { expanded = if (group.key in expanded) expanded - group.key else expanded + group.key })
                if (group.key in expanded) group.editions.drop(1).forEach { SeriesEditionRow(it, onOpenBook) }
                HorizontalDivider(Modifier.padding(horizontal = 24.dp))
            }
        }
        if (groups.isEmpty()) item { Text("No matching books found", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable internal fun SeriesEditionRow(book: CatalogBook, onOpenBook: (CatalogGroup) -> Unit,
    isRead: Boolean? = null, editionCount: Int = 1, expanded: Boolean = false, onToggleEditions: (() -> Unit)? = null, displayTitle: String = book.title) {
    Column {
        BookRow(displayTitle, book.author, book.coverUrl, book.series.orEmpty(), meta = formatLength(book.durationMs).orEmpty(),
            release = notableRelease(book.releaseDate), onClick = { onOpenBook(CatalogGroup("edition:${book.sourceId}:${book.id}", book, listOf(book))) })
        SeriesEditionStatusRow(book, isRead, editionCount, expanded, onToggleEditions)
    }
}

/** Recording language stays beside read status; the edition control remains a separate 48dp target. */
@Composable internal fun SeriesEditionStatusRow(book: CatalogBook, isRead: Boolean?, editionCount: Int,
    expanded: Boolean, onToggleEditions: (() -> Unit)?) {
    val language = book.language?.takeIf { it.isNotBlank() }?.let {
        when (it.lowercase(java.util.Locale.ROOT)) {
            "de", "deu", "ger", "german" -> "Deutsch"
            "en", "eng", "english" -> "English"
            "no", "nor", "nb", "nob" -> "Norsk"
            else -> it
        }
    }
    val editionsVisible = editionCount > 1 && onToggleEditions != null
    if (isRead != null || language != null || editionsVisible) Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp).heightIn(min = if (editionsVisible) 48.dp else 32.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        isRead?.let { Text(if (it) "Read" else "Unread", style = MaterialTheme.typography.labelMedium, color = Muted) }
        Box(Modifier.weight(1f)) {
            language?.let { label -> Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.small) {
                Text(label, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            } }
        }
        if (editionsVisible) TextButton(onClick = { onToggleEditions?.invoke() },
            modifier = Modifier.heightIn(min = 48.dp).semantics {
                contentDescription = if (expanded) "Hide other editions" else "Show $editionCount editions"
                stateDescription = if (expanded) "Expanded" else "Collapsed"
            }, contentPadding = PaddingValues(horizontal = 8.dp)) {
            Text("$editionCount editions", maxLines = 1)
            Spacer(Modifier.width(4.dp))
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
        }
    }
}
