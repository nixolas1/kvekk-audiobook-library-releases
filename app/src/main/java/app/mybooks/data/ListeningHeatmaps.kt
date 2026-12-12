package app.mybooks.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.time.DayOfWeek

/** Calendar totals use the original listening date, never a reconstructed session interval. */
internal fun listeningCalendarDays(state: ListeningActivityState, year: Int, today: LocalDate): Map<LocalDate, Long> =
    state.days.mapNotNull { row ->
        val day = runCatching { LocalDate.parse(row.date) }.getOrNull()
        if (day != null && day.year == year && day <= today && row.durationMs > 0) day to row.durationMs else null
    }.groupBy({ it.first }, { it.second }).mapValues { (_, values) -> values.sum() }

internal fun listeningCalendarWeeks(year: Int): List<List<LocalDate?>> {
    val first = LocalDate.of(year, 1, 1)
    val last = LocalDate.of(year, 12, 31)
    var monday = first.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    return buildList {
        while (monday <= last) {
            add((0L..6L).map { monday.plusDays(it).takeIf { day -> day.year == year } })
            monday = monday.plusWeeks(1)
        }
    }
}

internal fun listeningCalendarYears(state: ListeningActivityState, today: LocalDate): List<Int> =
    (state.days.mapNotNull { runCatching { LocalDate.parse(it.date) }.getOrNull()?.takeIf { date -> date <= today }?.year } + today.year)
        .distinct().sorted()

internal data class ListeningHour(val weekday: Int, val hour: Int, val durationMs: Long)

/** Legacy storage retains first start + measured total, not intervals: attribute, do not fabricate hours. */
internal fun listeningStartHours(state: ListeningActivityState, period: ListeningPeriod, today: LocalDate,
    zone: ZoneId = ZoneId.systemDefault()): List<ListeningHour> {
    val start = listeningPeriodStart(period, today)
    val grouped = state.sessions.filter { it.durationMs > 0 }.mapNotNull { session ->
        val day = runCatching { session.calendarDay() }.getOrNull() ?: return@mapNotNull null
        if (day > today || (start != null && day < start)) return@mapNotNull null
        val hour = session.recordedHour?.takeIf { it in 0..23 } ?: Instant.ofEpochMilli(session.startedAt).atZone(zone).hour
        Triple(day.dayOfWeek.value - 1, hour, session.durationMs)
    }.groupBy { it.first to it.second }.mapValues { (_, rows) -> rows.sumOf { it.third } }
    return (0..23).flatMap { hour -> (0..6).map { weekday -> ListeningHour(weekday, hour, grouped[weekday to hour] ?: 0) } }
}

internal fun exactListeningDuration(ms: Long): String {
    if (ms <= 0) return "0 seconds"
    val seconds = ms / 1000
    if (seconds == 0L) return "<1s"
    val parts = listOf(seconds / 3600 to "h", seconds % 3600 / 60 to "m", seconds % 60 to "s")
    return parts.filter { it.first > 0 }.joinToString(" ") { "${it.first}${it.second}" }
}

internal data class ListeningHourSlice(val date: String, val hour: Int, val durationMs: Long)

/** Split only measured intervals; never fill pauses between checkpoints. DST uses actual instants. */
internal fun splitListeningHours(startedAt: Long, durationMs: Long, zone: ZoneId): List<ListeningHourSlice> {
    var cursor = Instant.ofEpochMilli(startedAt)
    var remaining = durationMs.coerceAtLeast(0)
    return buildList {
        while (remaining > 0) {
            val local = cursor.atZone(zone)
            val nextHour = local.truncatedTo(java.time.temporal.ChronoUnit.HOURS).plusHours(1).toInstant()
            val nextDay = local.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant()
            val boundary = minOf(nextHour, nextDay)
            val size = minOf(remaining, java.time.Duration.between(cursor, boundary).toMillis().coerceAtLeast(1))
            add(ListeningHourSlice(local.toLocalDate().toString(), local.hour, size))
            cursor = cursor.plusMillis(size)
            remaining -= size
        }
    }
}

internal data class ListeningSessionSummary(val id: String, val bookId: String, val title: String,
    val startedAt: Long, val durationMs: Long)

/** Hour/day rows belong to one session; show its first retained start and retained measured total. */
internal fun recentListeningSessions(state: ListeningActivityState, period: ListeningPeriod, today: LocalDate): List<ListeningSessionSummary> {
    val start = listeningPeriodStart(period, today)
    return state.sessions.filter { it.durationMs > 0 }.groupBy { it.id }.mapNotNull { (id, rows) ->
        val retained = rows.filter { runCatching { it.calendarDay() <= today }.getOrDefault(false) }
        if (retained.none { row -> runCatching { start == null || row.calendarDay() >= start }.getOrDefault(false) }) return@mapNotNull null
        val first = retained.minBy { it.startedAt }
        ListeningSessionSummary(id, first.bookId, first.title, first.startedAt, retained.sumOf { it.durationMs })
    }.sortedByDescending { it.startedAt }
}
