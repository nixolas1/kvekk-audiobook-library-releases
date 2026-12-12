package app.mybooks.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.mybooks.data.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Dense data marks, quiet native chrome; dates and measured durations carry the detail. */
@Composable internal fun ListeningHeatmaps(activity: ListeningActivityState, period: ListeningPeriod, today: LocalDate) {
    val years = remember(activity.days, today) { listeningCalendarYears(activity, today) }
    var year by remember(today.year) { mutableIntStateOf(today.year) }
    val activeYear = year.takeIf { it in years } ?: today.year
    val days = remember(activity.days, activeYear, today) { listeningCalendarDays(activity, activeYear, today) }
    val weeks = remember(activeYear) { listeningCalendarWeeks(activeYear) }
    var selectedDay by remember(activeYear) { mutableStateOf<LocalDate?>(null) }
    val hours = remember(activity.sessions, period, today) { listeningStartHours(activity, period, today) }
    var selectedHourKey by remember(period) { mutableStateOf<Pair<Int, Int>?>(null) }
    val selectedHour = selectedHourKey?.let { key -> hours.firstOrNull { it.weekday == key.first && it.hour == key.second } }
    val dayPeak = days.values.maxOrNull() ?: 0
    val hourPeak = hours.maxOfOrNull { it.durationMs } ?: 0
    val weekdayNames = remember { (1..7).map { java.time.DayOfWeek.of(it).getDisplayName(TextStyle.SHORT, Locale.getDefault()) } }
    val dateFormat = remember { DateTimeFormatter.ofPattern("EEE, d MMM yyyy") }
    Column(Modifier.fillMaxWidth().padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Listening calendar", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { year = years[years.indexOf(activeYear) - 1] }, enabled = years.indexOf(activeYear) > 0) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Previous listening year")
            }
            Text(activeYear.toString(), style = MaterialTheme.typography.titleSmall)
            IconButton(onClick = { year = years[years.indexOf(activeYear) + 1] }, enabled = years.indexOf(activeYear) < years.lastIndex) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Next listening year")
            }
        }
        Text("January–December · tap a day", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().padding(start = 32.dp)) {
            (1..12).forEach { month -> Text(java.time.Month.of(month).getDisplayName(TextStyle.SHORT, Locale.getDefault()),
                style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f), softWrap = false,
                overflow = androidx.compose.ui.text.style.TextOverflow.Visible) }
        }
        Row(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                weekdayNames.forEachIndexed { index, name -> Box(Modifier.height(12.dp).width(32.dp)) {
                    if (index in listOf(0, 2, 4)) Text(name, style = MaterialTheme.typography.labelSmall)
                } }
            }
            Row(Modifier.weight(1f).testTag("listening-calendar"), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                weeks.forEach { week ->
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        week.forEach { day ->
                            if (day == null) Spacer(Modifier.fillMaxWidth().height(12.dp)) else HeatCell(days[day] ?: 0, dayPeak,
                                selectedDay == day, "${dateFormat.format(day)}: ${exactListeningDuration(days[day] ?: 0)}",
                                Modifier.fillMaxWidth().height(12.dp).testTag("listening-day-$day"), enabled = day <= today) { selectedDay = day }
                        }
                    }
                }
            }
        }
        HeatLegend()
        Text(selectedDay?.let { "${dateFormat.format(it)} · ${exactListeningDuration(days[it] ?: 0)}" }
            ?: if (days.isEmpty()) "No listening recorded in $activeYear. Play a book with activity tracking enabled to start." else "${exactListeningDuration(days.values.sum())} recorded in $activeYear",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("listening-day-selection"))
        Text("Time of day", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
        Text(period.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (hours.any { it.durationMs > 0 }) {
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.width(40.dp))
            weekdayNames.forEach { Text(it, style = MaterialTheme.typography.labelMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f)) }
        }
        Column(Modifier.testTag("listening-hours"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            (0..23).forEach { hour ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.width(36.dp).height(14.dp)) {
                        if (hour % 3 == 0) Text("%02d:00".format(hour), style = MaterialTheme.typography.labelSmall)
                    }
                    (0..6).forEach { weekday ->
                        val cell = hours[hour * 7 + weekday]
                        HeatCell(cell.durationMs, hourPeak, selectedHour == cell,
                            "${weekdayNames[weekday]} %02d:00–%02d:00: %s".format(hour, hour + 1, exactListeningDuration(cell.durationMs)),
                            Modifier.weight(1f).height(14.dp).testTag("listening-hour-$weekday-$hour")) { selectedHourKey = cell.weekday to cell.hour }
                    }
                }
            }
        }
        HeatLegend()
        }
        Text(selectedHour?.let { "${weekdayNames[it.weekday]} %02d:00–%02d:00 · %s".format(it.hour, it.hour + 1, exactListeningDuration(it.durationMs)) }
            ?: if (hours.none { it.durationMs > 0 }) "No timed listening recorded in this period." else "Tap a time slot for its recorded listening duration",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("listening-hour-selection"))
        Text(if (activity.sessions.any { it.recordedHour == null && it.durationMs > 0 })
            "New listening uses the hour recorded during playback. Older sessions are grouped by start hour in your current time zone; their timing is approximate."
            else "Listening is grouped by the local weekday and hour recorded during playback.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable private fun heatColor(value: Long, peak: Long): Color {
    if (value <= 0 || peak <= 0) return MaterialTheme.colorScheme.surfaceContainerHighest
    val level = (value.toDouble() / peak).let { when { it <= .25 -> 0; it <= .5 -> 1; it <= .75 -> 2; else -> 3 } }
    return if (MaterialTheme.colorScheme.surface.luminance() < .5f)
        listOf(Color(0xFF294D32), Color(0xFF467E45), Color(0xFF7AB868), Color(0xFFB7DF98))[level]
    else listOf(Color(0xFFB7D8A5), Color(0xFF79B563), Color(0xFF468C3E), Color(0xFF246331))[level]
}

@Composable private fun HeatCell(value: Long, peak: Long, selected: Boolean, description: String,
    modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(modifier.background(if (enabled) heatColor(value, peak) else MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(2.dp))
        .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, RoundedCornerShape(2.dp)) else Modifier)
        .semantics { contentDescription = description }
        .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Show listening duration", onClick = onClick))
}

@Composable private fun HeatLegend() {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        Text("Less", style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.width(8.dp))
        (0..4).forEach { Box(Modifier.padding(end = 4.dp).size(12.dp).background(heatColor(it.toLong(), 4), RoundedCornerShape(2.dp))) }
        Text("More", style = MaterialTheme.typography.labelSmall)
    }
}
