package app.mybooks.ui

import app.mybooks.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.data.*
import app.mybooks.playback.*
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ProfileScreen(onPage: (String) -> Unit, onImport: () -> Unit, onLink: () -> Unit,
    books: List<Book> = emptyList(), activeBookId: String? = null, current: () -> HistoryPosition = { HistoryPosition(0, 0) },
    chapters: List<AudioChapter> = emptyList(), onReturn: (ListeningEvent) -> Unit = {}, playing: Boolean = false,
    updateNotice: @Composable () -> Unit = {}) {
    val context = LocalContext.current
    val repository = remember(context) { ListeningActivityRepository.get(context) }
    val frogStore = remember(context) { FrogAvatarStore(context) }
    var avatar by remember(frogStore) { mutableStateOf(frogStore.read()) }
    val activity by repository.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var clear by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var listeningPeriod by remember { mutableStateOf(ListeningPeriod.WEEK) }
    var eventsBook by remember { mutableStateOf<Book?>(null) }
    if (clear) AlertDialog(onDismissRequest = { clear = false }, title = { Text("Clear listening activity?") },
        text = { Text("Removes measured time, dated completions and sessions, and starts a new tracking period. Books, progress and player action history stay saved.") },
        confirmButton = { TextButton(onClick = { scope.launch { runCatching { repository.clear() }.onSuccess { clear = false } } }) { Text("Clear activity") } },
        dismissButton = { TextButton(onClick = { clear = false }) { Text("Cancel") } })
    if (history && eventsBook == null) ModalBottomSheet(onDismissRequest = { history = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SheetSystemBars()
        ListeningSessionHistory(activity, books, listeningPeriod, onPeriod = { listeningPeriod = it }, onEvents = { eventsBook = it })
    }
    eventsBook?.let { book -> ProfileBookHistory(book, activeBookId, current, chapters, onReturn,
        onDismiss = { eventsBook = null }, playing = playing) }

    val scroll = rememberScrollState()
    Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            updateNotice()
            ProfileListeningSection(activity, onHistory = { history = true },
                onEnabled = repository::setEnabled, onClear = { clear = true },
                selectedPeriod = listeningPeriod, onPeriod = { listeningPeriod = it })
            HorizontalDivider(Modifier.padding(vertical = 16.dp, horizontal = 12.dp))
            FrogProfileRow(avatar, frogStore, repository) { avatar = it }
            listOf(
                ProfileEntry("Sources", R.string.profile_sources, R.string.profile_sources_detail, Icons.Rounded.Extension),
                ProfileEntry("Languages", R.string.profile_languages, R.string.profile_languages_detail, Icons.Rounded.Translate),
                ProfileEntry("Downloads", R.string.profile_downloads, R.string.profile_downloads_detail, Icons.Rounded.Download),
                ProfileEntry("Playback", R.string.profile_playback, R.string.profile_playback_detail, Icons.Rounded.Headphones),
                ProfileEntry("Appearance & storage", R.string.profile_appearance, R.string.profile_appearance_detail, Icons.Rounded.Tune),
                ProfileEntry("Backup & restore", R.string.backup_title, R.string.profile_backup_detail, Icons.Rounded.Backup),
                ProfileEntry("About & Help", R.string.about_title, R.string.profile_about_detail, Icons.Rounded.Info),
            ).forEach { entry ->
                ListItem(headlineContent = { Text(stringResource(entry.title)) }, supportingContent = { Text(stringResource(entry.detail)) },
                    leadingContent = { Icon(entry.icon, null) }, trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) },
                    modifier = Modifier.clickable(role = Role.Button) { onPage(entry.route) }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background))
            }
            HorizontalDivider(Modifier.padding(vertical = 16.dp, horizontal = 12.dp))
            TextButton(onClick = onImport) { Icon(Icons.Rounded.FileOpen, null); Spacer(Modifier.width(12.dp)); Text(stringResource(R.string.ui_import_audio_files_0a8f7b)) }
            TextButton(onClick = onLink) { Icon(Icons.Rounded.Link, null); Spacer(Modifier.width(12.dp)); Text(stringResource(R.string.ui_download_from_a_link_ac6d6b)) }
        }
        Spacer(Modifier.height(24.dp))
        FrogPondScene(scrollOffset = scroll.value, avatar = avatar)
    }
}

private data class ProfileEntry(val route: String, val title: Int, val detail: Int, val icon: androidx.compose.ui.graphics.vector.ImageVector)

/** Read the position supplier only in this open sheet's restart scope, never in the full Profile. */
@Composable
internal fun ProfileBookHistory(book: Book, activeBookId: String?, current: () -> HistoryPosition,
    chapters: List<AudioChapter>, onReturn: (ListeningEvent) -> Unit, onDismiss: () -> Unit, playing: Boolean) {
    val active = book.id == activeBookId
    ListeningHistorySheet(book, current = if (active) current() else HistoryPosition(book.trackIndex, book.positionMs),
        chapters = if (active) chapters else emptyList(), onReturn = onReturn, onDismiss = onDismiss,
        allowReturn = active, playing = playing && active)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ProfileListeningSection(activity: ListeningActivityState,
    onHistory: () -> Unit, onEnabled: (Boolean) -> Unit, onClear: () -> Unit,
    selectedPeriod: ListeningPeriod? = null, onPeriod: (ListeningPeriod) -> Unit = {}) {
    var localPeriod by remember { mutableStateOf(ListeningPeriod.WEEK) }
    val period = selectedPeriod ?: localPeriod
    var periodMenu by remember { mutableStateOf(false) }
    var explanation by remember { mutableStateOf(false) }
    val today = LocalDate.now()
    val totals = listeningTotals(activity, period, today)
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp)) {
        val summaryStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Normal)
        val labelStyle = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)
        val periodColor = MaterialTheme.colorScheme.primary
        val periodLabel = if (period == ListeningPeriod.WEEK) "last 7 days" else period.label.lowercase()
        val periodWord = periodLabel.removePrefix("this ")
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(activityDuration(totals.durationMs)) }
                withStyle(SpanStyle(fontSize = labelStyle.fontSize, fontWeight = FontWeight.Medium)) { append(" listened") }
            }, style = summaryStyle, modifier = Modifier.alignByBaseline())
            Box(Modifier.alignByBaseline()) {
                Row(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Change listening period") { periodMenu = true },
                    verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.clearAndSetSemantics { text = AnnotatedString(periodLabel) }, verticalAlignment = Alignment.CenterVertically) {
                        if (periodLabel.startsWith("this ")) Text("this ", style = labelStyle, softWrap = false)
                        Text(periodWord, style = labelStyle, color = periodColor, softWrap = false,
                            modifier = Modifier.drawBehind {
                                val underlineY = size.height - 3.dp.toPx()
                                drawLine(periodColor, Offset(0f, underlineY), Offset(size.width, underlineY), strokeWidth = 2f)
                            })
                        Spacer(Modifier.width(2.dp))
                        Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp), tint = periodColor)
                    }
                }
                DropdownMenu(expanded = periodMenu, onDismissRequest = { periodMenu = false }) {
                    ListeningPeriod.entries.forEach { option -> DropdownMenuItem(text = { Text(option.label) }, onClick = { localPeriod = option; onPeriod(option); periodMenu = false }) }
                }
            }
        }
        activity.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Text(buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("${totals.finishedWorks}") }
            withStyle(SpanStyle(fontSize = labelStyle.fontSize, fontWeight = FontWeight.Medium)) {
                append(if (totals.finishedWorks == 1) " book finished" else " books finished")
            }
        }, style = summaryStyle, modifier = Modifier.padding(top = 8.dp, bottom = 12.dp))
        RecentListeningBars(activity, period, today)
        if (!activity.enabled) Text("Activity tracking is paused", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onHistory, contentPadding = PaddingValues(end = 12.dp)) { Icon(Icons.Rounded.History, null); Spacer(Modifier.width(8.dp)); Text("History") }
            TextButton(onClick = { explanation = !explanation }, contentPadding = PaddingValues(start = 12.dp)) { Text("About activity"); Icon(if (explanation) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null) }
        }
        if (explanation) {
            Text("Time measures confirmed playback on this device. Pauses, buffering and seeks add no time; speed does not multiply it. Cast time is not counted. Finished counts distinct books completed through confirmed playback in this period. Marking a book read does not count.", style = MaterialTheme.typography.bodySmall)
            Text("Activity stays on this device for 12 months and is excluded from portable backups. Day groups keep the calendar date recorded during listening. A crash may lose the final 30 seconds.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Track listening activity", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Switch(checked = activity.enabled, onCheckedChange = onEnabled)
            }
            TextButton(onClick = onClear) { Text("Clear activity") }
        }
    }
}

/** Exact values remain available to accessibility without crowding narrow monthly columns. */
@Composable private fun RecentListeningBars(activity: ListeningActivityState, period: ListeningPeriod, today: LocalDate, showEmpty: Boolean = true) {
    val buckets = listeningBuckets(activity, period, today)
    val peak = buckets.maxOfOrNull { it.durationMs } ?: 0L
    if (peak == 0L) {
        if (showEmpty) Text("No listening recorded in this period.", style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val unit = if (peak > 3_600_000L) 3_600_000L else 60_000L
    val scale = ((peak + unit - 1) / unit).coerceAtLeast(1) * unit
    val fullFormat = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
    val labelFormat = DateTimeFormatter.ofPattern(if (period == ListeningPeriod.WEEK) "EEE" else if (period == ListeningPeriod.MONTH) "d" else "MMM")
    val outline = MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(when (period) {
            ListeningPeriod.WEEK -> "Listening per day"
            ListeningPeriod.MONTH -> "Listening per week"
            else -> "Listening per month"
        }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.width(44.dp).height(104.dp), verticalArrangement = Arrangement.SpaceBetween) {
                Text(activityDuration(scale), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("0 min", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.weight(1f).drawBehind {
                listOf(0f, .5f, 1f).forEach { fraction ->
                    val y = 96.dp.toPx() * fraction
                    drawLine(outline, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                }
            }, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
                buckets.forEachIndexed { index, bucket ->
                    Column(Modifier.weight(1f).clearAndSetSemantics {
                        contentDescription = "${fullFormat.format(bucket.start)} to ${fullFormat.format(bucket.end)}: ${activityDuration(bucket.durationMs)} listened"
                    }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.BottomCenter) {
                            if (bucket.durationMs > 0) Box(Modifier.fillMaxWidth().height((96 * bucket.durationMs.toFloat() / scale).coerceAtLeast(1f).dp)
                                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)))
                        }
                        // Keep long-period labels readable rather than shrinking every month to fit.
                        Text(if (buckets.size <= 7 || index % 2 == 0 || index == buckets.lastIndex) labelFormat.format(bucket.start) else "",
                            style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center,
                            maxLines = 1, softWrap = false, modifier = Modifier.wrapContentWidth(unbounded = true),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (peak == 0L && showEmpty) Text("No listening recorded in this period.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

internal fun activityDuration(ms: Long): String = when {
    ms == 0L -> "0 min"
    ms < 60_000 -> "<1 min"
    ms < 3_600_000 -> "${ms / 60_000} min"
    else -> "${ms / 3_600_000}h ${ms % 3_600_000 / 60_000}m"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun ListeningSessionHistory(activity: ListeningActivityState, books: List<Book>, period: ListeningPeriod,
    onPeriod: (ListeningPeriod) -> Unit, onEvents: (Book) -> Unit) {
    var periodMenu by remember { mutableStateOf(false) }
    val today = LocalDate.now()
    val insights = remember(activity, books, period, today) { listeningInsights(activity, books, period, today) }
    val booksById = remember(books) { books.associateBy { it.id } }
    val sessions = remember(activity.sessions, period, today) { recentListeningSessions(activity, period, today) }
    var expandedSessions by remember(period) { mutableStateOf(false) }
    val totals = listeningTotals(activity, period, today)
    val dayFormat = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
    val emptyPeriod = totals.durationMs == 0L && insights.finishedBooks.isEmpty() && insights.activity.isEmpty()
    val peakBookDuration = insights.activity.maxOfOrNull { it.durationMs }?.coerceAtLeast(1L) ?: 1L
    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 32.dp)) {
        item {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.Center) {
                Text("Listening history", style = MaterialTheme.typography.titleLarge, modifier = Modifier.align(Alignment.CenterVertically))
                Box {
                    TextButton(onClick = { periodMenu = true }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                        Text(period.label, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)
                        Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = periodMenu, onDismissRequest = { periodMenu = false }) {
                        ListeningPeriod.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(option.label) }, onClick = { onPeriod(option); periodMenu = false })
                        }
                    }
                }
            }
            activity.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            if (emptyPeriod) {
                Text("No listening recorded in this period.", style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(top = 8.dp))
                Text(if (activity.enabled) "Try another period or play a book to start tracking." else "Activity tracking is paused",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp))
            } else {
                Text("${activityDuration(totals.durationMs)} listened · ${totals.finishedWorks} ${if (totals.finishedWorks == 1) "book" else "books"} finished",
                    style = MaterialTheme.typography.bodyLarge)
                RecentListeningBars(activity, period, today, showEmpty = false)
                if (!activity.enabled) Text("Activity tracking is paused", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            }
        }
        item { ListeningHeatmaps(activity, period, today) }
        if (emptyPeriod) return@LazyColumn
        item {
            Row(Modifier.fillMaxWidth().padding(top = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Recent sessions", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (sessions.size > 3) TextButton(onClick = { expandedSessions = !expandedSessions }) {
                    Text(if (expandedSessions) "Show fewer" else "Show all (${sessions.size})")
                }
            }
            Text("Started listening · time listened", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (sessions.isEmpty()) Text("No sessions recorded in this period.", style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 8.dp))
        }
        items(if (expandedSessions) sessions else sessions.take(3), key = { "session:${it.id}" }) { session ->
            val started = java.time.Instant.ofEpochMilli(session.startedAt).atZone(java.time.ZoneId.systemDefault())
            HistoryBookRow(booksById[session.bookId]?.title ?: session.title, booksById[session.bookId], onEvents,
                details = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).format(started),
                summary = exactListeningDuration(session.durationMs))
        }
        item {
            Text("Finished books", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 24.dp, bottom = 8.dp))
            if (insights.finishedBooks.isEmpty()) {
                Text("No books finished in this period.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (insights.finishedBooks.count { it.calendarDays != null } >= 2) {
                val averageDays = insights.averageDaysToFinish
                val averageSessions = insights.averageSessionsPerBook
                if (averageDays != null && averageSessions != null) Text(
                    "Average: ${insightNumber(averageDays)} ${if (averageDays == 1.0) "day" else "days"} · ${insightNumber(averageSessions)} ${if (averageSessions == 1.0) "session" else "sessions"} per book",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp))
            }
        }
        items(insights.finishedBooks, key = { "finished:${it.workKey}" }) { finished ->
            HistoryBookRow(finished.title, booksById[finished.bookId], onEvents,
                details = "Finished ${dayFormat.format(finished.finishedDay)}",
                summary = if (finished.calendarDays != null) {
                    "${finished.calendarDays} ${if (finished.calendarDays == 1L) "day" else "days"} to finish · ${sessionLabel(finished.sessionCount)} · ${activityDuration(finished.durationMs)} listened"
                } else "Start unknown · ${sessionLabel(finished.sessionCount)} recorded")
        }
        item {
            if (insights.finishedBooks.isNotEmpty()) Text("From first recorded listen to finish, including earlier periods.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp))
            Text("Activity this period", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 24.dp, bottom = 8.dp))
            if (insights.activity.isEmpty()) Text("No book activity in this period.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(insights.activity, key = { "activity:${it.bookId}" }) { activityBook ->
            HistoryBookRow(activityBook.title, booksById[activityBook.bookId], onEvents,
                details = "Last listened ${dayFormat.format(activityBook.lastDay)}",
                summary = "${activityDuration(activityBook.durationMs)} · ${sessionLabel(activityBook.sessionCount)} · ${activityBook.activeDays} ${if (activityBook.activeDays == 1) "active day" else "active days"}",
                proportion = activityBook.durationMs.toFloat() / peakBookDuration)
        }
    }
}

@Composable private fun HistoryBookRow(title: String, book: Book?, onEvents: (Book) -> Unit, details: String,
    summary: String, proportion: Float? = null) {
    val action = if (book != null) Modifier.clickable(role = Role.Button, onClickLabel = "Open book events") { onEvents(book) }
        .semantics { contentDescription = "Events for $title" } else Modifier
    Row(Modifier.fillMaxWidth().then(action).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(summary, style = MaterialTheme.typography.bodyMedium)
            Text(details + if (book == null) " · Removed from library" else "", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (proportion != null) Box(Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(2.dp))) {
                Box(Modifier.fillMaxWidth(proportion.coerceIn(0f, 1f)).fillMaxHeight()
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp)))
            }
        }
        if (book != null) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

private fun sessionLabel(count: Int) = "$count ${if (count == 1) "session" else "sessions"}"
private fun insightNumber(value: Double): String = if (value % 1.0 == 0.0) value.toInt().toString() else String.format(java.util.Locale.getDefault(), "%.1f", value)
