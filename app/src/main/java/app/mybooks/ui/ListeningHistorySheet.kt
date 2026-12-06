@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.data.Book
import app.mybooks.playback.LastSleepSession
import app.mybooks.playback.HistoryPosition
import app.mybooks.playback.AudioChapter
import app.mybooks.playback.ListeningEvent
import app.mybooks.playback.ListeningHistory
import app.mybooks.playback.returnPosition
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.Date
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun ListeningHistorySheet(book: Book, current: HistoryPosition, chapters: List<AudioChapter>, onReturn: (ListeningEvent) -> Unit, onDismiss: () -> Unit, sleepSession: LastSleepSession? = null, onSleepReturn: (LastSleepSession) -> Unit = {}, allowReturn: Boolean = true) {
    val context = LocalContext.current
    val history = remember(context) { ListeningHistory.get(context) }
    val all by history.events.collectAsStateWithLifecycle()
    // Journal order stays authoritative if the phone clock changes between actions.
    val events = remember(all, book.id) {
        all.filter { it.bookId == book.id && historyVisibleEvent(it) }.asReversed()
    }
    val latestPosition by rememberUpdatedState(current)
    var buttonPosition by remember(book.id) { mutableStateOf(current) }
    // Keep labels calm during playback, but refresh immediately after a journaled action or chapter change.
    LaunchedEffect(book.id, current.trackIndex, current.chapter, events.firstOrNull()?.id) {
        buttonPosition = latestPosition
        while (isActive) {
            delay(10_000)
            buttonPosition = latestPosition
        }
    }
    val time = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
    val zone = remember { ZoneId.systemDefault() }
    val today = LocalDate.now(zone)
    val date = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
    ModalBottomSheet(onDismissRequest = onDismiss,
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surface) {
        SheetSystemBars()
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.History, null)
            Text("Listening history", Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif)
            IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close listening history") }
        }
        if (!allowReturn && events.isNotEmpty()) Text("Open this book in the player to return to an event.", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
        if (events.isEmpty()) Text("Your next play, pause or seek will appear here.", Modifier.padding(24.dp))
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(start = 24.dp, top = 16.dp, end = 24.dp, bottom = 32.dp)) {
            itemsIndexed(events, key = { _, event -> event.id }) { index, event ->
                historyDateHeading(event.occurredAt, events.getOrNull(index - 1)?.occurredAt, today, zone)?.let { day ->
                    Text(date.format(day), Modifier.padding(start = 40.dp, bottom = 12.dp),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HistoryTimelineEntry(event, time.format(Date(event.occurredAt)), historySeekDelta(event, book),
                    historyReturnLabel(event.returnPosition, buttonPosition, chapters),
                    first = index == 0, last = index == events.lastIndex,
                    canReturn = allowReturn && event.returnPosition.trackIndex in book.tracks.indices && event.returnPosition.positionMs >= 0 &&
                        !book.tracks[event.returnPosition.trackIndex].uri.startsWith("missing:"),
                    onReturn = { onReturn(event) })
                if (sleepSession != null && event.action == "Stopped by sleep timer" &&
                    kotlin.math.abs(event.occurredAt - sleepSession.endedAt) < 2_000) {
                    TextButton(onClick = { onSleepReturn(sleepSession) }, modifier = Modifier.padding(start = 40.dp).heightIn(min = 48.dp)) {
                        Text("Back to where the timer started")
                    }
                }

            }
        }
    }
}

@Composable
private fun HistoryTimelineEntry(event: ListeningEvent, occurredAt: String, delta: Long?, returnLabel: HistoryReturnLabel, first: Boolean, last: Boolean,
    canReturn: Boolean, onReturn: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val destination = event.returnPosition
    val before = event.before
    val after = HistoryPosition(event.trackIndex, event.positionMs, event.chapter)
    val moved = before != null && (before.trackIndex != after.trackIndex || before.positionMs != after.positionMs)
    val chapterChanged = before != null && (before.trackIndex != after.trackIndex || before.chapter != after.chapter)
    val returnDescription = if (returnLabel.direction == HistoryReturnDirection.HERE) "Already here" else "Go to ${returnLabel.text}"
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(28.dp).fillMaxHeight().drawBehind {
            drawLine(colors.outlineVariant, Offset(size.width / 2, if (first) 14.dp.toPx() else 0f),
                Offset(size.width / 2, if (last) 14.dp.toPx() else size.height), strokeWidth = 1.dp.toPx())
        }) {
            Surface(shape = CircleShape, color = colors.surface, modifier = Modifier.size(28.dp)) {
                Box(contentAlignment = Alignment.Center) { Icon(historyActionIcon(event.action), null, Modifier.size(20.dp), tint = colors.primary) }
            }
        }
        Column(Modifier.weight(1f).padding(bottom = if (last) 0.dp else 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(event.action, Modifier.weight(1f, fill = false).alignByBaseline(), style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("at $occurredAt", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        maxLines = 1, modifier = Modifier.alignByBaseline())
                }
                if (first) Surface(shape = RoundedCornerShape(6.dp), color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
                    Text("Latest", Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall)
                }
            }
            if (chapterChanged) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(historyChapter(before!!), Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                Text(historyChapter(after), Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (before == null) Text("Recorded at", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                Text(clock(if (moved) before!!.positionMs else destination.positionMs),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                if (moved) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                    Text(clock(after.positionMs), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    if (delta != null && delta != 0L) Surface(shape = RoundedCornerShape(6.dp), color = colors.surfaceVariant) {
                        Text(historyDeltaLabel(delta), Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    }
                }
            }
            OutlinedButton(onClick = onReturn, enabled = canReturn && returnLabel.direction != HistoryReturnDirection.HERE,
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = returnDescription }) {
                Icon(Icons.AutoMirrored.Rounded.Undo, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(returnLabel.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (!canReturn) Text("This audio file is no longer linked.", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

private fun historyActionIcon(action: String): ImageVector = when {
    action.contains("restored", ignoreCase = true) -> Icons.Rounded.History
    action.contains("skip", ignoreCase = true) -> Icons.Rounded.SwapHoriz
    action.contains("rewind", ignoreCase = true) -> Icons.Rounded.Replay
    action.contains("seek", ignoreCase = true) -> Icons.Rounded.SwapHoriz
    action.contains("pause", ignoreCase = true) -> Icons.Rounded.Pause
    action.contains("finished", ignoreCase = true) -> Icons.Rounded.CheckCircle
    action.contains("chapter", ignoreCase = true) -> Icons.Rounded.MenuBook
    action.contains("started", ignoreCase = true) || action.contains("resumed", ignoreCase = true) -> Icons.Rounded.PlayArrow
    else -> Icons.Rounded.History
}
