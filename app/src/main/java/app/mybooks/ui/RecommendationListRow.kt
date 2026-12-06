@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.mybooks.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mybooks.sources.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Keep useful human-readable tags, preserving the catalog's order and spelling. */
internal fun recommendationTags(book: CatalogBook): List<String> = book.tags.asSequence().map { it.trim() }
    .filter { it.length >= 3 && !it.all { char -> char.isDigit() } }.distinctBy { it.lowercase(Locale.ROOT) }.take(4).toList()

internal fun recommendationRelease(book: CatalogBook, today: LocalDate = LocalDate.now()): String? =
    recordingDay(book)?.let { day ->
        "${if (day.isAfter(today)) "Releases" else "Released"} ${day.format(DateTimeFormatter.ofPattern("d MMM yyyy"))}"
    }

internal fun recommendationNarrators(value: String): List<String> = value.split(",", " & ", " and ")
    .map { it.trim() }.filter { it.isNotBlank() }

internal fun visibleNarrators(names: List<String>, max: Int = 3): Pair<List<String>, Int> {
    val shown = names.take(max)
    return shown to (names.size - shown.size)
}

/** Strings are prepared with the page on Default rather than reparsed as rows scroll into view. */
internal class RecommendationRowDisplay(val tags: String?, val release: String?,
    val narrators: Pair<List<String>, Int>?, val rating: InlineRatingDisplay?)

internal fun recommendationRowDisplay(book: CatalogBook, today: LocalDate = LocalDate.now()) = RecommendationRowDisplay(
    recommendationTags(book).takeIf { it.isNotEmpty() }?.joinToString(" · "), recommendationRelease(book, today),
    book.narrator?.takeIf { it.isNotBlank() }?.let { visibleNarrators(recommendationNarrators(it)) }, inlineRatingDisplay(book))

@Composable internal fun RecommendationListRow(
    pick: PersonalPick, isRead: Boolean, onOpen: () -> Unit, onSave: (() -> Unit)?,
    onMarkRead: () -> Unit, onMarkSeriesRead: (() -> Unit)?, onNarrator: ((String) -> Unit)?,
    display: RecommendationRowDisplay,
    onArchive: (() -> Unit)? = null, onDislike: (() -> Unit)? = null, allowRead: Boolean = true,
) {
    val book = pick.group.book
    var menu by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().combinedClickable(role = Role.Button, onClickLabel = "Open ${book.title}", onClick = onOpen, onLongClickLabel = "Book actions", onLongClick = { menu = true }), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            NaturalCover(book.title, book.coverUrl, Modifier.width(120.dp), maxHeight = 180.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row {
                    Text(book.title, Modifier.weight(1f), fontFamily = FontFamily.Serif, fontSize = 16.sp, lineHeight = 22.sp)
                    Icon(Icons.Rounded.ChevronRight, null)
                }
                Text(book.author, style = MaterialTheme.typography.bodyMedium)
                book.series?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
                display.narrators?.let { (names, hiddenCount) ->
                    FlowRow {
                        Text("Narrated by ", style = MaterialTheme.typography.bodySmall, color = Muted)
                        names.forEachIndexed { index, name ->
                            Text(name, modifier = if (onNarrator != null) Modifier.clickable(
                                role = Role.Button, onClickLabel = "Browse narrator $name", onClick = { onNarrator(name) }
                            ) else Modifier, style = MaterialTheme.typography.bodySmall,
                                color = if (onNarrator != null) MaterialTheme.colorScheme.primary else Muted,
                                fontWeight = if (onNarrator != null) FontWeight.Medium else null)
                            if (index < names.lastIndex) Text(", ", style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                        if (hiddenCount > 0) Text(", …", modifier = Modifier.semantics {
                            contentDescription = "and $hiddenCount more narrators"
                        }, style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                }
                val rating = display.rating
                val release = display.release
                FlowRow(verticalArrangement = Arrangement.Center) {
                    if (rating != null) InlineBookRating(rating)
                    if (rating != null && release != null) Text(" · ", Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.bodySmall, color = Muted)
                    release?.let { Text(it, Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.bodySmall, color = Muted) }
                }
            }
        }
        display.tags?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
        if (pick.reason.isNotBlank()) Text(pick.reason, style = MaterialTheme.typography.bodySmall, color = Muted)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            onSave?.let { save -> OutlinedButton(onClick = save) { Text("Add to library") } }
            if (allowRead && !isRead) TextButton(onClick = onMarkRead, modifier = Modifier.semantics { stateDescription = "Unread" }) { Text("Mark as read") }
            else if (allowRead) FilledTonalButton(onClick = onMarkRead, modifier = Modifier.semantics { stateDescription = "Read" }) {
                Icon(Icons.Rounded.Check, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Read")
            }
            Spacer(Modifier.weight(1f))
            if (onArchive != null || onDislike != null || (!book.series.isNullOrBlank() && onMarkSeriesRead != null)) {
                Box(Modifier.offset(x = 12.dp)) {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More actions for ${book.title}") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        onArchive?.let { action -> DropdownMenuItem(text = { Text("Archive recommendation") }, onClick = { menu = false; action() }) }
                        onDislike?.let { action -> DropdownMenuItem(text = { Text("Thumbs down · recommend less") }, onClick = { menu = false; action() }) }
                        if (allowRead && !book.series.isNullOrBlank() && onMarkSeriesRead != null) DropdownMenuItem(text = { Text("Mark series as read…") }, onClick = { menu = false; onMarkSeriesRead() })
                    }
                }
            }
        }
        HorizontalDivider()
    }
}

/** Static geometry avoids motion while keeping the recommendation list's cover and text rhythm. */
@Composable internal fun RecommendationListRowPlaceholder() {
    val color = MaterialTheme.colorScheme.surfaceContainerHigh
    Column(Modifier.fillMaxWidth().clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.width(120.dp).height(170.dp).clip(RoundedCornerShape(8.dp)).background(color))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth().height(16.dp).clip(MaterialTheme.shapes.extraSmall).background(color))
                Box(Modifier.fillMaxWidth(.8f).height(16.dp).clip(MaterialTheme.shapes.extraSmall).background(color))
                Box(Modifier.fillMaxWidth(.7f).height(12.dp).clip(MaterialTheme.shapes.extraSmall).background(color))
                Box(Modifier.fillMaxWidth(.5f).height(12.dp).clip(MaterialTheme.shapes.extraSmall).background(color))
            }
        }
        Box(Modifier.width(112.dp).height(32.dp).clip(MaterialTheme.shapes.extraLarge).background(color))
        HorizontalDivider()
    }
}
