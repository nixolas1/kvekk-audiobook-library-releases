@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mybooks.ui

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.data.LanguagePreferences

import android.Manifest
import android.graphics.Bitmap
import coil.request.ImageRequest
import coil.size.Size
import coil.transform.Transformation
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.mybooks.sources.ReleaseEntry
import app.mybooks.sources.LanguageFilter
import app.mybooks.data.ReleaseState
import app.mybooks.R
import coil.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.launch

/** Test fixtures may replace catalog IO while keeping the real detail/acquisition UI. */
internal val LocalDetailCatalogLoader = staticCompositionLocalOf<(suspend (String) -> app.mybooks.sources.CatalogSearchBatch)?> { null }

internal const val RECENT_RELEASE_WINDOW_DAYS = 30L

internal fun isPastRelease(entry: ReleaseEntry, today: LocalDate): Boolean =
    entry.day?.let { it.isBefore(today) || it == today && entry.available } == true

internal fun isRecentRelease(entry: ReleaseEntry, today: LocalDate): Boolean =
    isPastRelease(entry, today) && entry.day?.let { !it.isBefore(today.minusDays(RECENT_RELEASE_WINDOW_DAYS)) } == true

private fun releaseMonth(entry: ReleaseEntry): YearMonth? = entry.day?.let(YearMonth::from)
    ?: entry.date?.takeIf { it.length == 7 }?.let { runCatching { YearMonth.parse(it) }.getOrNull() }

internal data class AgendaSections(
    val recentlyReleased: List<ReleaseEntry>,
    val upcoming: List<ReleaseEntry>,
    val released: List<ReleaseEntry>,
)

/** One canonical filtered/sorted source for the default agenda and full release history.
 *  Each section keeps the best-ranked edition per work, so a work can be both recently released and upcoming. */
internal fun agendaSections(
    entries: List<ReleaseEntry>,
    hidden: Set<String>,
    languageFilter: LanguageFilter,
    todayFor: (ReleaseEntry) -> LocalDate,
    month: String? = null,
): AgendaSections {
    val filtered = entries.asSequence()
        .filter { it.key !in hidden && languageFilter.allows(it.book) }
        .filter { month == null || releaseMonth(it)?.toString() == month }
        .toList()
    val recentlyReleased = filtered.filter { isRecentRelease(it, todayFor(it)) }
        .sortedByDescending { it.day }
        .distinctBy { it.workKey }
    val released = filtered.filter { isPastRelease(it, todayFor(it)) }
        .sortedByDescending { it.day }
        .distinctBy { it.workKey }
    val upcoming = filtered.filterNot { isPastRelease(it, todayFor(it)) }
        .sortedWith(compareBy<ReleaseEntry> { it.day == null }.thenBy { it.day ?: LocalDate.MAX }.thenBy { it.date == null }.thenBy { it.date.orEmpty() })
        .distinctBy { it.workKey }
    return AgendaSections(recentlyReleased, upcoming, released)
}

/** Recording-specific calendar copy. Date passage never confirms provider availability. */
internal fun releaseRelative(entry: ReleaseEntry, today: LocalDate, quantity: (Int, Int) -> String): String {
    val day = entry.day ?: return if (entry.date?.length == 7) "Month announced" else "Date to be announced"
    val distance = ChronoUnit.DAYS.between(today, day).toInt()
    return when {
        distance > 0 -> quantity(R.plurals.release_in_days, distance)
        distance == 0 -> if (entry.available) "Available today" else "Scheduled for today"
        entry.available -> quantity(R.plurals.release_days_ago, -distance)
        else -> quantity(R.plurals.release_days_ago, -distance)
    }
}

/** "Nov 18th" (year appended outside the current one). Other locales keep their own "18. nov" order without English ordinals. */
internal fun releaseShortDate(day: LocalDate, today: LocalDate, locale: Locale = Locale.getDefault()): String {
    val month = DateTimeFormatter.ofPattern("MMM", locale).format(day).trimEnd('.')
    val english = locale.language == "en"
    val n = day.dayOfMonth
    val suffix = if (n in 11..13) "th" else when (n % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
    val text = if (english) "$month $n$suffix" else "$n. $month"
    return when {
        day.year == today.year -> text
        english -> "$text, ${day.year}"
        else -> "$text ${day.year}"
    }
}

/** The exact short date, or the truthful month/unknown fallback. */
internal fun releaseDateText(entry: ReleaseEntry, today: LocalDate, locale: Locale = Locale.getDefault()): String {
    entry.day?.let { return releaseShortDate(it, today, locale) }
    val month = entry.date?.takeIf { it.length == 7 }?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
        ?: return "Date to be announced"
    return month.format(DateTimeFormatter.ofPattern("MMMM yyyy", locale))
}

/** Countdown/status phrase for a confirmed day ("4 days", "Tomorrow", "Available today"); null for month-only and unknown dates. */
internal fun releaseLead(entry: ReleaseEntry, today: LocalDate, quantity: (Int, Int) -> String): String? {
    val day = entry.day ?: return null
    val distance = ChronoUnit.DAYS.between(today, day).toInt()
    return when {
        distance > 1 -> quantity(R.plurals.release_in_days, distance)
        distance == 1 -> "Tomorrow"
        distance == 0 -> if (entry.available) "Available today" else "Scheduled for today"
        else -> quantity(R.plurals.release_days_ago, -distance)
    }
}

/** Compact one-line form: "11 days · Nov 25th". */
internal fun releaseDateLine(entry: ReleaseEntry, today: LocalDate, locale: Locale = Locale.getDefault(), quantity: (Int, Int) -> String): String {
    val date = releaseDateText(entry, today, locale)
    return releaseLead(entry, today, quantity)?.let { "$it · $date" } ?: date
}

/** Keep short-date tokens together on wrap ("Dec\u00a022nd") so wrapping prefers the separator over mid-date orphans. */
internal fun formatReleaseDateLineForDisplay(dateLine: String): String {
    if (dateLine == "Date to be announced") return dateLine
    val separator = " · "
    val separatorIndex = dateLine.lastIndexOf(separator)
    if (separatorIndex < 0) return dateLine.replace(' ', '\u00a0')
    val dateStart = separatorIndex + separator.length
    return dateLine.substring(0, dateStart) + dateLine.substring(dateStart).replace(' ', '\u00a0')
}

/** Positive whole-day countdown that the lead starts with (null for today/tomorrow/passed/month-only/unknown). */
internal fun releaseCountdownDays(entry: ReleaseEntry, today: LocalDate): Int? =
    entry.day?.let { ChronoUnit.DAYS.between(today, it).toInt() }?.takeIf { it > 1 }

@Composable internal fun ReleaseAgenda(
    state: ReleaseState,
    onBack: () -> Unit,
    onOpen: (ReleaseEntry) -> Unit,
    onReminder: (String, Boolean) -> Unit,
    onHide: (String) -> Unit,
    onPermissionChanged: () -> Unit = {},
    onActivateReminder: suspend (String) -> Boolean = { key -> onReminder(key, true); false },
    todayFor: (ReleaseEntry) -> LocalDate,
    modifier: Modifier = Modifier,
    sampleLabel: String? = null,
) {
    val context = LocalContext.current
    val languageFilter by remember(context) { LanguagePreferences.get(context) }.filter.collectAsStateWithLifecycle()
    var released by rememberSaveable { mutableStateOf(false) }
    var reminderEntry by remember { mutableStateOf<ReleaseEntry?>(null) }
    var permissionDenied by remember { mutableStateOf(false) }
    var month by rememberSaveable { mutableStateOf<String?>(null) }
    var monthMenu by remember { mutableStateOf(false) }
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val allSections = remember(state.entries, state.hidden, languageFilter, todayFor) {
        agendaSections(state.entries, state.hidden, languageFilter, todayFor)
    }
    val sections = remember(state.entries, state.hidden, languageFilter, month, todayFor) {
        agendaSections(state.entries, state.hidden, languageFilter, todayFor, month)
    }
    val months = (if (released) allSections.released else allSections.recentlyReleased + allSections.upcoming)
        .mapNotNull(::releaseMonth).distinct().let { if (released) it.sortedDescending() else it.sorted() }
    val recentEntries = if (released) emptyList() else sections.recentlyReleased
    val upcomingEntries = if (released) emptyList() else sections.upcoming
    val entries = if (released) sections.released else emptyList()
    androidx.activity.compose.BackHandler(onBack = onBack)
    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to Discover") }
            Text("Releases", style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Serif)
        }
        Row(Modifier.padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!released, { released = false; month = null }, { Text("Upcoming") })
            FilterChip(released, { released = true; month = null }, { Text("Released") })
            Box {
                TextButton(onClick = { monthMenu = true }) { Text(month?.let { YearMonth.parse(it).format(DateTimeFormatter.ofPattern("MMM yyyy")) } ?: "Month") }
                DropdownMenu(monthMenu, { monthMenu = false }) {
                    DropdownMenuItem({ Text("All known dates") }, { month = null; monthMenu = false })
                    months.forEach { value -> DropdownMenuItem({ Text(value.format(DateTimeFormatter.ofPattern("MMMM yyyy"))) }, { month = value.toString(); monthMenu = false }) }
                }
            }
            if (month != null || scroll.firstVisibleItemIndex > 1) TextButton(onClick = { month = null; scope.launch { scroll.animateScrollToItem(0) } }) { Text("Today") }
        }
        LazyColumn(state = scroll, contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item("coverage") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    sampleLabel?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary) }
                    Text("From your follows and listened series · known dates only.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (permissionDenied) Text("Reminder saved. Notifications are off; your reminder stays in this agenda.", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (entries.isEmpty() && recentEntries.isEmpty() && upcomingEntries.isEmpty()) item("empty") {
                Column(Modifier.padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (month != null) "No known releases this month" else if (released) "No known past releases" else "No known upcoming releases", style = MaterialTheme.typography.titleMedium)
                    Text("Follow an author or series from book details. Cached dates stay here while offline.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (month != null) TextButton(onClick = { month = months.firstOrNull { it.toString() > month!! }?.toString() }) { Text("Next known month") }
                }
            }
            if (recentEntries.isNotEmpty()) {
                item("recent-heading") { Text("Recently released", style = MaterialTheme.typography.titleMedium) }
                itemsIndexed(recentEntries, key = { _, entry -> "recent:${entry.key}" }) { _, entry ->
                    RecentReleaseCard(entry, todayFor(entry), { onOpen(entry) }, { onHide(entry.key) })
                }
            }
            if (upcomingEntries.isNotEmpty()) {
                item("upcoming-heading") { Text("Upcoming", style = MaterialTheme.typography.titleMedium) }
                itemsIndexed(upcomingEntries, key = { _, entry -> "upcoming:${entry.key}" }) { index, entry ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val group = entry.day?.format(DateTimeFormatter.ofPattern("MMMM yyyy")) ?: if (entry.date?.length == 7) "Month announced" else "Date to be announced"
                        val previous = upcomingEntries.getOrNull(index - 1)?.let { it.day?.format(DateTimeFormatter.ofPattern("MMMM yyyy")) ?: if (it.date?.length == 7) "Month announced" else "Date to be announced" }
                        if (index == 0 || group != previous) Text(group, style = MaterialTheme.typography.titleSmall)
                        ReleaseCard(entry, index == 0, true, entry.key in state.reminders, todayFor(entry), { onOpen(entry) }, { reminderEntry = entry }, { onHide(entry.key) })
                    }
                }
            }
            itemsIndexed(entries, key = { _, entry -> entry.key }) { index, entry ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val group = entry.day?.format(DateTimeFormatter.ofPattern("MMMM yyyy")) ?: if (entry.date?.length == 7) "Month announced" else "Date to be announced"
                    val previous = entries.getOrNull(index - 1)?.let { it.day?.format(DateTimeFormatter.ofPattern("MMMM yyyy")) ?: if (it.date?.length == 7) "Month announced" else "Date to be announced" }
                    if (index == 0 || group != previous) Text(group, style = MaterialTheme.typography.titleSmall)
                    ReleaseCard(entry, index == 0, !released, entry.key in state.reminders, todayFor(entry), { onOpen(entry) }, { reminderEntry = entry }, { onHide(entry.key) })
                }
            }
        }
    }
    ReleaseReminderDialog(reminderEntry, state, onReminder, { reminderEntry = null }, onPermissionChanged, { permissionDenied = true }, onActivateReminder)
}

@Composable internal fun RecentReleaseCard(entry: ReleaseEntry, today: LocalDate, onOpen: () -> Unit, onHide: () -> Unit) {
    val context = LocalContext.current
    var options by remember { mutableStateOf(false) }
    val dateLine = releaseDateLine(entry, today) { id, count -> context.resources.getQuantityString(id, count, count) }
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 96.dp).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(72.dp).clip(MaterialTheme.shapes.small)) { Cover(entry.book.title, entry.book.coverUrl, Modifier.fillMaxSize()) }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(entry.book.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(formatReleaseDateLineForDisplay(dateLine), Modifier.semantics { contentDescription = dateLine }, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                if (!entry.available) Text("Availability unconfirmed", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                Text(entry.book.author, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box {
                IconButton(onClick = { options = true }) { Icon(Icons.Rounded.MoreVert, "Options for ${entry.book.title}") }
                DropdownMenu(options, { options = false }) {
                    Text(entry.reason, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                    DropdownMenuItem({ Text("Hide title") }, { options = false; onHide() })
                }
            }
        }
    }
}

/** The inline card and agenda share the same explicit reminder and permission contract. */
@Composable internal fun ReleaseReminderDialog(entry: ReleaseEntry?, state: ReleaseState,
    onReminder: (String, Boolean) -> Unit, onDismiss: () -> Unit,
    onPermissionChanged: () -> Unit, onPermissionDenied: () -> Unit,
    onActivateReminder: suspend (String) -> Boolean = { key -> onReminder(key, true); false }) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingKey by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf(false) }
    val activate by rememberUpdatedState(onActivateReminder)
    val denied by rememberUpdatedState(onPermissionDenied)
    fun save(key: String) {
        if (saving) return
        saving = true
        scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            try {
                val scheduled = activate(key)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                    if (scheduled) android.widget.Toast.makeText(context.applicationContext, "Notification created!", android.widget.Toast.LENGTH_SHORT).show()
                    else if (!app.mybooks.releases.ReleaseAlarmReceiver.notificationsAllowed(context)) denied()
                    onDismiss()
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { saveError = true }
            finally { saving = false }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        val key = pendingKey
        pendingKey = null
        if (key != null) save(key)
        onPermissionChanged()
    }
    if (saveError) AlertDialog(onDismissRequest = { saveError = false }, title = { Text("Reminder could not be saved") },
        text = { Text("Try setting the reminder again.") }, confirmButton = { TextButton(onClick = { saveError = false }) { Text("OK") } })
    entry?.let { entry ->
        val set = entry.key in state.reminders
        AlertDialog(onDismissRequest = onDismiss, title = { Text(if (set) "Edit reminder" else "Remind me") }, text = {
            Text("${entry.book.title}\nOn release day at 10:00 device local time. Delivery may be delayed by Android. Following alone does not enable reminders.")
        }, confirmButton = {
            TextButton(enabled = !saving && pendingKey == null, onClick = {
                if (set) onDismiss() else {
                    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        pendingKey = entry.key
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else save(entry.key)
                }
            }) { Text(if (set) "Keep release-day reminder" else "On release day") }
        }, dismissButton = {
            Row {
                if (set) TextButton(onClick = { onReminder(entry.key, false); onDismiss() }) { Text("Remove") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        })
    }
}
@Composable internal fun ReleaseCard(entry: ReleaseEntry, featured: Boolean, upcoming: Boolean, reminderSet: Boolean, today: LocalDate,
    onOpen: () -> Unit, onReminder: () -> Unit, onHide: () -> Unit) {
    if (featured && upcoming) {
        FeaturedUpcomingReleaseCard(entry, reminderSet, today, onOpen, onReminder, onHide)
        return
    }
    if (upcoming) {
        CompactUpcomingReleaseCard(entry, reminderSet, today, onOpen, onReminder, onHide)
        return
    }
    val resources = LocalContext.current.resources
    val exactDate = releaseDateText(entry, today)
    val fullDate = entry.day?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)) ?: exactDate
    val relative = releaseRelative(entry, today) { id, days -> resources.getQuantityString(id, days, days) }
    var options by remember { mutableStateOf(false) }
    val ink = Color(0xFFFFF8EF)
    Card(Modifier.fillMaxWidth().clickable(onClickLabel = "Open details for ${entry.book.title}", onClick = onOpen), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest)) {
        Box(Modifier.fillMaxWidth()) {
            if (!entry.book.coverUrl.isNullOrBlank()) {
                // One complete original fills its natural bounds; quiet dark edges preserve all cover lettering.
                Box(Modifier.matchParentSize().background(Color(0xFF292723)))
                AsyncImage(entry.book.coverUrl, null, Modifier.matchParentSize(), contentScale = ContentScale.Fit, alpha = 1f)
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .50f), Color.Black.copy(alpha = .08f), Color.Black.copy(alpha = .75f)))))
            } else Box(Modifier.matchParentSize().background(Color(0xFF43382F)))
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = "Open details for ${entry.book.title}" }
                    .clickable(onClickLabel = "Open details for ${entry.book.title}", onClick = onOpen), verticalAlignment = Alignment.CenterVertically) {
                    Text(entry.book.title, Modifier.weight(1f, fill = false), color = ink,
                        style = if (featured) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif)
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.padding(start = 8.dp).size(24.dp), tint = ink)
                }
                entry.book.series?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = ink) }
                Text(entry.book.author, style = MaterialTheme.typography.bodyMedium, color = ink)
                Spacer(Modifier.height(if (featured) 116.dp else 48.dp))
                if (entry.book.coverUrl.isNullOrBlank()) Text("No artwork", color = ink, style = MaterialTheme.typography.labelSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(entry.reason, color = ink, style = MaterialTheme.typography.bodySmall)

                    }
                    Box {
                        IconButton(onClick = { options = true }) { Icon(Icons.Rounded.MoreVert, "Options for ${entry.book.title}", tint = ink) }
                        DropdownMenu(options, { options = false }) {
                            Text("${entry.attribution} · ${entry.region}" + entry.book.language?.let { " · $it" }.orEmpty(), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                            Text("Checked " + if (entry.checkedAt > 0) java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(entry.checkedAt)) else "Unknown", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                            DropdownMenuItem({ Text("Hide title") }, { options = false; onHide() }) }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(exactDate, Modifier.weight(1f).semantics { contentDescription = fullDate }, color = ink, style = MaterialTheme.typography.titleLarge)
                    Text(relative, Modifier.weight(1f, fill = false), color = ink, style = MaterialTheme.typography.titleLarge)
                    if (upcoming) FilledTonalIconButton(onClick = onReminder, enabled = entry.day?.let { !it.isBefore(today) } == true,
                        modifier = Modifier.size(48.dp).semantics {
                            selected = reminderSet
                            contentDescription = if (entry.day == null) "A day reminder for ${entry.book.title} needs a confirmed date" else if (reminderSet) "Reminder set for ${entry.book.title}. Edit or remove reminder" else "Remind me about ${entry.book.title}"
                        }) { Icon(if (reminderSet) Icons.Rounded.NotificationsActive else Icons.Outlined.NotificationsNone, null, Modifier.size(24.dp)) }
                }
                if (entry.day?.isBefore(today) == true && !entry.available) Text("Availability unconfirmed", color = ink, style = MaterialTheme.typography.bodyMedium)

            }
        }
    }
}

/** Blur a tiny artwork copy instead of relying on Android 12-only RenderEffect. */
internal object ReleaseBackdropBlur : Transformation {
    override val cacheKey = "release-backdrop-boxblur-48-v1"
    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val side = 48
        val scaled = Bitmap.createScaledBitmap(input, side, side, true)
        var pixels = IntArray(side * side)
        scaled.getPixels(pixels, 0, side, 0, 0, side, side)
        // Three separable box passes approximate a Gaussian blur; never process the full jacket.
        repeat(3) {
            val horizontal = IntArray(pixels.size)
            val blurred = IntArray(pixels.size)
            for (y in 0 until side) for (x in 0 until side) {
                var red = 0; var green = 0; var blue = 0
                for (offset in -4..4) {
                    val pixel = pixels[y * side + (x + offset).coerceIn(0, side - 1)]
                    red += pixel shr 16 and 255; green += pixel shr 8 and 255; blue += pixel and 255
                }
                horizontal[y * side + x] = (255 shl 24) or ((red / 9) shl 16) or ((green / 9) shl 8) or (blue / 9)
            }
            for (y in 0 until side) for (x in 0 until side) {
                var red = 0; var green = 0; var blue = 0
                for (offset in -4..4) {
                    val pixel = horizontal[(y + offset).coerceIn(0, side - 1) * side + x]
                    red += pixel shr 16 and 255; green += pixel shr 8 and 255; blue += pixel and 255
                }
                blurred[y * side + x] = (255 shl 24) or ((red / 9) shl 16) or ((green / 9) shl 8) or (blue / 9)
            }
            pixels = blurred
        }
        return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
    }
}

internal val ReleaseBellInset = 12.dp
internal val ReleaseBellEndInset = 16.dp

/** Separate title and artwork fields keep the jacket readable and every action independent. */
@Composable private fun FeaturedUpcomingReleaseCard(entry: ReleaseEntry, reminderSet: Boolean, today: LocalDate,
    onOpen: () -> Unit, onReminder: () -> Unit, onHide: () -> Unit) {
    val context = LocalContext.current
    val resources = context.resources
    val backdrop = remember(context, entry.book.coverUrl) { ImageRequest.Builder(context).data(entry.book.coverUrl)
        .allowHardware(false).size(96).transformations(ReleaseBackdropBlur).build() }
    val dateText = releaseDateText(entry, today)
    val lead = releaseLead(entry, today) { id, count -> resources.getQuantityString(id, count, count) }
    val fullDate = entry.day?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)) ?: dateText
    val relative = releaseRelative(entry, today) { id, count -> resources.getQuantityString(id, count, count) }
    val ink = Color(0xFFFFF8EF)
    val supportingInk = ink.copy(alpha = .82f)
    var options by remember { mutableStateOf(false) }
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Open details for ${entry.book.title}" },
        colors = CardDefaults.cardColors(containerColor = Color(0xFF24232B))) {
        Box(Modifier.fillMaxWidth()) {
            // Artwork remains truly blurred on every supported Android version.
            if (!entry.book.coverUrl.isNullOrBlank()) AsyncImage(backdrop, null,
                modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop,
                colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.3f) }))
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                0f to Color.Black.copy(alpha = .62f), .45f to Color.Black.copy(alpha = .76f), 1f to Color.Black.copy(alpha = .76f))))
            val bell: @Composable () -> Unit = {
                FilledTonalIconButton(onClick = onReminder, enabled = entry.day?.let { !it.isBefore(today) } == true,
                    modifier = Modifier.size(48.dp).semantics {
                        selected = reminderSet
                        contentDescription = if (entry.day == null) "A day reminder for ${entry.book.title} needs a confirmed date" else if (reminderSet) "Reminder set for ${entry.book.title}. Edit or remove reminder" else "Remind me about ${entry.book.title}"
                    }, colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = ink.copy(alpha = .15f), contentColor = ink,
                        disabledContainerColor = ink.copy(alpha = .08f), disabledContentColor = ink.copy(alpha = .45f))) {
                    Icon(if (reminderSet) Icons.Rounded.NotificationsActive else Icons.Outlined.NotificationsNone, null, Modifier.size(24.dp))
                }
            }
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = ReleaseBellInset, end = ReleaseBellEndInset, bottom = 4.dp)) {
                // Keep the date centred with the bell and align the countdown to its baseline.
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Layout(modifier = Modifier.weight(1f), content = {
                        Box {
                            if (lead != null) {
                                val countLength = releaseCountdownDays(entry, today)?.toString()?.takeIf { lead.startsWith(it) }?.length ?: 0
                                val styledLead = remember(lead, countLength) { buildAnnotatedString {
                                    append(lead)
                                    if (countLength > 0) addStyle(SpanStyle(fontSize = 32.sp, fontWeight = FontWeight.Bold), 0, countLength)
                                } }
                                Text(styledLead, Modifier.semantics { contentDescription = relative }, color = ink,
                                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, lineHeight = 24.sp), fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Text(dateText, Modifier.widthIn(max = 180.dp).padding(start = 8.dp)
                            .semantics { contentDescription = fullDate }, color = Color(0xFFF1B278), textAlign = TextAlign.End,
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, lineHeight = 24.sp), fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }) { measurables, constraints ->
                        val loose = constraints.copy(minWidth = 0, minHeight = 0)
                        val date = measurables[1].measure(loose)
                        val countdown = measurables[0].measure(loose.copy(maxWidth = (constraints.maxWidth - date.width).coerceAtLeast(0)))
                        val height = maxOf(48.dp.roundToPx(), date.height)
                        val dateY = (height - date.height) / 2
                        layout(constraints.maxWidth, height) {
                            date.placeRelative(constraints.maxWidth - date.width, dateY)
                            if (lead != null) countdown.placeRelative(0, dateY + date[FirstBaseline] - countdown[FirstBaseline])
                        }
                    }
                    Spacer(Modifier.width(20.dp))
                    bell()
                }
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(96.dp).clip(MaterialTheme.shapes.medium)) {
                        Cover(entry.book.title, entry.book.coverUrl, Modifier.fillMaxSize())
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(entry.book.title, color = ink, style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp),
                            fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        entry.book.series?.takeIf { it.isNotBlank() }?.let { Text(it, color = supportingInk, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        entry.book.author.takeIf { it.isNotBlank() }?.let { Text(it, color = supportingInk, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
                // Bottom-aligned: the reason's baseline meets the bottom of the overflow dots (glyph ends 16dp above the 48dp target's bottom edge).
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                    Text(entry.reason, Modifier.weight(1f).padding(bottom = 12.dp), color = supportingInk, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Box {
                        IconButton(onClick = { options = true }, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.MoreVert, "Options for ${entry.book.title}", tint = ink) }
                        DropdownMenu(options, { options = false }) {
                            Text("${entry.attribution} · ${entry.region}" + entry.book.language?.let { " · $it" }.orEmpty(), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                            Text("Checked " + if (entry.checkedAt > 0) java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(entry.checkedAt)) else "Unknown", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                            DropdownMenuItem({ Text("Hide title") }, { options = false; onHide() })
                        }
                    }
                }
            }
        }
    }
}

/** Later upcoming releases: the featured card's family (blurred artwork, dark scrim, cover tile, amber date) at about half its height. */
@Composable private fun CompactUpcomingReleaseCard(entry: ReleaseEntry, reminderSet: Boolean, today: LocalDate,
    onOpen: () -> Unit, onReminder: () -> Unit, onHide: () -> Unit) {
    val context = LocalContext.current
    val resources = context.resources
    val backdrop = remember(context, entry.book.coverUrl) { ImageRequest.Builder(context).data(entry.book.coverUrl)
        .allowHardware(false).size(96).transformations(ReleaseBackdropBlur).build() }
    val dateLine = releaseDateLine(entry, today) { id, count -> resources.getQuantityString(id, count, count) }
    val fullDate = entry.day?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)) ?: dateLine
    val relative = releaseRelative(entry, today) { id, count -> resources.getQuantityString(id, count, count) }
    val ink = Color(0xFFFFF8EF)
    val supportingInk = ink.copy(alpha = .82f)
    var options by remember { mutableStateOf(false) }
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Open details for ${entry.book.title}" },
        colors = CardDefaults.cardColors(containerColor = Color(0xFF24232B))) {
        Box(Modifier.fillMaxWidth()) {
            if (!entry.book.coverUrl.isNullOrBlank()) AsyncImage(backdrop, null,
                modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop,
                colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.3f) }))
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                0f to Color.Black.copy(alpha = .62f), .45f to Color.Black.copy(alpha = .76f), 1f to Color.Black.copy(alpha = .76f))))
            // Bell top-right and overflow bottom-right share one 48dp column, so a long title never moves them.
            Row(Modifier.fillMaxWidth().heightIn(min = 120.dp).padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(80.dp).clip(MaterialTheme.shapes.medium)) {
                    Cover(entry.book.title, entry.book.coverUrl, Modifier.fillMaxSize())
                }
                Column(Modifier.weight(1f).padding(start = 12.dp, end = 60.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(entry.book.title, color = ink, style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(formatReleaseDateLineForDisplay(dateLine), Modifier.semantics { contentDescription = if (entry.day != null) "$fullDate, $relative" else fullDate },
                        color = Color(0xFFF1B278), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    entry.book.series?.takeIf { it.isNotBlank() }?.let { Text(it, color = supportingInk, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    entry.book.author.takeIf { it.isNotBlank() }?.let { Text(it, color = supportingInk, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
            FilledTonalIconButton(onClick = onReminder, enabled = entry.day?.let { !it.isBefore(today) } == true,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = ReleaseBellInset, end = ReleaseBellEndInset).size(48.dp).semantics {
                    selected = reminderSet
                    contentDescription = if (entry.day == null) "A day reminder for ${entry.book.title} needs a confirmed date" else if (reminderSet) "Reminder set for ${entry.book.title}. Edit or remove reminder" else "Remind me about ${entry.book.title}"
                }, colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = ink.copy(alpha = .15f), contentColor = ink,
                    disabledContainerColor = ink.copy(alpha = .08f), disabledContentColor = ink.copy(alpha = .45f))) {
                Icon(if (reminderSet) Icons.Rounded.NotificationsActive else Icons.Outlined.NotificationsNone, null, Modifier.size(24.dp))
            }
            Box(Modifier.align(Alignment.BottomEnd).padding(bottom = 12.dp, end = ReleaseBellEndInset)) {
                IconButton(onClick = { options = true }, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.MoreVert, "Options for ${entry.book.title}", tint = ink) }
                DropdownMenu(options, { options = false }) {
                    Text(entry.reason, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                    Text("${entry.attribution} · ${entry.region}" + entry.book.language?.let { " · $it" }.orEmpty(), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                    Text("Checked " + if (entry.checkedAt > 0) java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(entry.checkedAt)) else "Unknown", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                    DropdownMenuItem({ Text("Hide title") }, { options = false; onHide() })
                }
            }
        }
    }
}

@Composable internal fun ReleaseDaySheet(entries: List<ReleaseEntry>, onDismiss: () -> Unit, onAgenda: () -> Unit, onOpen: (ReleaseEntry) -> Unit) {
    SheetSystemBars()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (entries.any { it.day?.isBefore(LocalDate.now()) == true }) "Recent releases · last 7 days" else "Released today", style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Serif)
            Text("Newly reported for titles you follow. A scheduled date does not confirm availability.", style = MaterialTheme.typography.bodyMedium)
            entries.take(4).forEach { entry -> TextButton(onClick = { onOpen(entry) }) { Text(entry.book.title) } }
            Button(onClick = onAgenda, Modifier.fillMaxWidth()) { Text("Open release agenda") }
            TextButton(onClick = onDismiss) { Text("Dismiss") }
        }
    }
}
