@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.mybooks.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Discovery hierarchy: title, genuine series/position, author, then recording and source details. */
@Composable internal fun DiscoveryBookRow(
    title: String, series: String?, author: String, cover: String?, status: String,
    meta: String = "", release: String? = null, onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null, trailing: @Composable (() -> Unit)? = null,
) {
    Surface(modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick,
        onLongClick = onLongClick, onLongClickLabel = "Book options"), color = Color.Transparent) {
        Row(Modifier.heightIn(min = 96.dp).padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            NaturalCover(title, cover, Modifier.widthIn(max = 60.dp), maxHeight = 80.dp)
            Column(Modifier.weight(1f)) {
                Text(title, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                series?.trim()?.takeIf(String::isNotEmpty)?.let { label ->
                    Text(label, Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Normal,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text(author, Modifier.padding(top = 2.dp), color = Muted, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (meta.isNotBlank()) Text(meta, Modifier.padding(top = 2.dp), color = Muted,
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (release != null) Text(release, Modifier.padding(top = 6.dp), color = Blue,
                    style = MaterialTheme.typography.labelMedium)
                Text(status, Modifier.padding(top = if (release == null) 6.dp else 2.dp), color = Blue,
                    style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            trailing?.invoke()
        }
    }
}
