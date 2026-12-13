@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.Redo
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import app.mybooks.data.Book
import app.mybooks.playback.LastSleepSession
import app.mybooks.playback.HistoryPosition
import app.mybooks.playback.AudioChapter
import app.mybooks.playback.ListeningEvent
import app.mybooks.playback.ListeningHistory
import app.mybooks.playback.returnPosition
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import java.util.Date
import java.util.concurrent.atomic.AtomicReference
import java.time.LocalDate
import java.time.ZoneId

@Composable
internal fun ListeningHistorySheet(book: Book, current: HistoryPosition, chapters: List<AudioChapter>, onReturn: (ListeningEvent) -> Unit, onDismiss: () -> Unit, sleepSession: LastSleepSession? = null, onSleepReturn: (LastSleepSession) -> Unit = {}, allowReturn: Boolean = true, playing: Boolean = false) {
    val context = LocalContext.current
    val history = remember(context) { ListeningHistory.get(context) }
    val all by history.events.collectAsStateWithLifecycle()
    // Journal order stays authoritative if the phone clock changes between actions.
    val events = remember(all, book.id) {
        all.filter { it.bookId == book.id && historyVisibleEvent(it) }.asReversed()
    }
    val latestPosition = rememberUpdatedState(current)
    var buttonPosition by remember(book.id) { mutableStateOf(current) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Remember the position seen on ON_STOP so a return during continuous playback refreshes
    // promptly when the first fresh position arrives after ON_START instead of waiting 10 s.
    val stoppedPosition = remember(book.id, lifecycle) { AtomicReference<HistoryPosition?>(null) }
    DisposableEffect(book.id, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) stoppedPosition.set(latestPosition.value)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // Keep labels calm during playback, but refresh immediately after a journaled action, chapter change, or return from background.
    LaunchedEffect(book.id, current.trackIndex, current.chapter, events.firstOrNull()?.id,
        playing, if (playing) null else current, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val staleAfterStop = stoppedPosition.getAndSet(null)
            val positionOnStart = latestPosition.value
            buttonPosition = positionOnStart
            if (playing) {
                if (staleAfterStop != null && positionOnStart == staleAfterStop) {
                    buttonPosition = snapshotFlow { latestPosition.value }.first { it != staleAfterStop }
                }
                while (isActive) {
                    delay(10_000)
                    buttonPosition = latestPosition.value
                }
            }
        }
    }
    val time = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
    val zone = remember { ZoneId.systemDefault() }
    val today = LocalDate.now(zone)
    val groups = remember(events, zone) { historySessionGroups(events, zone) }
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
            items(groups, key = { it.events.first().id }) { group ->
                val heading = historySessionHeading(group.events.last().occurredAt, today, zone)
                Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(heading, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    if (group === groups.first()) Text("Latest", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary)
                }
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp).testTag("history-session-${group.events.first().id}")) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 16.dp)) {
                        group.events.forEachIndexed { index, event ->
                            val destination = event.returnPosition
                            val linked = destination.trackIndex in book.tracks.indices && destination.positionMs >= 0 &&
                                !book.tracks[destination.trackIndex].uri.startsWith("missing:")
                            HistoryTimelineEntry(event, time.format(Date(event.occurredAt)), historySeekDelta(event, book),
                                historyReturnLabel(destination, buttonPosition, chapters), chapters,
                                first = index == 0, last = index == group.events.lastIndex,
                                canReturn = allowReturn && linked, missingFile = !linked,
                                onReturn = { onReturn(event) },
                                sleepSession = sleepSession?.takeIf { event.action == "Stopped by sleep timer" &&
                                    kotlin.math.abs(event.occurredAt - it.endedAt) < 2_000 },
                                onSleepReturn = onSleepReturn)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryTimelineEntry(event: ListeningEvent, occurredAt: String, delta: Long?, returnLabel: HistoryReturnLabel,
    chapters: List<AudioChapter>, first: Boolean, last: Boolean, canReturn: Boolean, missingFile: Boolean,
    onReturn: () -> Unit, sleepSession: LastSleepSession?, onSleepReturn: (LastSleepSession) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val before = event.before
    val after = HistoryPosition(event.trackIndex, event.positionMs, event.chapter)
    val moved = before != null && (before.trackIndex != after.trackIndex || before.positionMs != after.positionMs)
    val returnDescription = if (returnLabel.direction == HistoryReturnDirection.HERE) "Already here" else "Go to ${returnLabel.text}"
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).testTag("history-event-${event.id}"),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(occurredAt, Modifier.width(58.dp).padding(top = 5.dp).testTag("history-clock-${event.id}"),
            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        Box(Modifier.width(24.dp).fillMaxHeight().drawBehind {
            drawLine(colors.outlineVariant, Offset(size.width / 2, if (first) 12.dp.toPx() else 0f),
                Offset(size.width / 2, if (last) 12.dp.toPx() else size.height), strokeWidth = 1.dp.toPx())
        }) {
            Surface(shape = CircleShape, color = if (event.action.contains("sleep", true)) colors.secondaryContainer else colors.primaryContainer,
                modifier = Modifier.size(24.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(historyActionIcon(event.action), null, Modifier.size(16.dp),
                        tint = if (event.action.contains("sleep", true)) colors.onSecondaryContainer else colors.onPrimaryContainer)
                }
            }
        }
        Column(Modifier.weight(1f).padding(bottom = if (last) 0.dp else 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(historyActionLabel(event.action), style = MaterialTheme.typography.titleSmall)
            if (moved) {
                Text(historyPositionLabel(before!!, chapters), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                    Text(historyPositionLabel(after, chapters), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                if (delta != null && delta != 0L) Text(historyDeltaLabel(delta), style = MaterialTheme.typography.labelSmall, color = colors.primary)
            } else {
                Text(historyPositionLabel(after, chapters), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            OutlinedButton(onClick = onReturn, enabled = canReturn && returnLabel.direction != HistoryReturnDirection.HERE,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = returnDescription }) {
                Icon(if (returnLabel.direction == HistoryReturnDirection.FORWARD) Icons.AutoMirrored.Rounded.Redo else Icons.AutoMirrored.Rounded.Undo,
                    null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(returnLabel.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (missingFile) Text("This audio file is no longer linked.", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            if (sleepSession != null) TextButton(onClick = { onSleepReturn(sleepSession) }, enabled = canReturn,
                modifier = Modifier.heightIn(min = 48.dp)) { Text("Back to where the timer started") }
        }
    }
}

private fun historyActionIcon(action: String): ImageVector = when {
    action.contains("sleep", ignoreCase = true) -> Icons.Rounded.Bedtime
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
