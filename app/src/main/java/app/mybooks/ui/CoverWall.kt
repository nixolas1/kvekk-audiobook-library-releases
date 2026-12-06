package app.mybooks.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.mybooks.sources.*

internal data class CoverWallEntry(val key: String, val title: String, val author: String, val cover: String?, val context: String = "")

/** Keep the first provider result; unknown authors retain their recording identity. */
internal fun orderedRelatedWorks(books: List<CatalogBook>): List<CatalogBook> = books.distinctBy(::catalogWorkKey)

/** A row-based wall shares the parent's exact lazy-list position, headers and error states. */
internal fun LazyListScope.coverWall(entries: List<CoverWallEntry>, onOpen: (String) -> Unit) {
    items(entries.chunked(2), key = { "cover-wall:${it.first().key}" }, contentType = { "cover-wall" }) { row ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            row.forEach { entry -> CoverWallBook(entry, Modifier.weight(1f)) { onOpen(entry.key) } }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable private fun CoverWallBook(entry: CoverWallEntry, modifier: Modifier, onOpen: () -> Unit) {
    Column(modifier.clickable(role = Role.Button, onClickLabel = "Open ${entry.title}", onClick = onOpen)
        .heightIn(min = 48.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        NaturalCover(entry.title, entry.cover, Modifier.fillMaxWidth(), maxHeight = 224.dp)
        Text(entry.title, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Serif)
        Text(entry.author, style = MaterialTheme.typography.bodySmall, color = Muted)
        if (entry.context.isNotBlank()) Text(entry.context, style = MaterialTheme.typography.labelSmall, color = Muted)
    }
}
