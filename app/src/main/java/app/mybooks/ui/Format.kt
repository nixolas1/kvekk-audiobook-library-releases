package app.mybooks.ui

import app.mybooks.data.Book
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

// Pure display helpers. Every function returns null (or a neutral value) for missing data so callers omit it instead of guessing.

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** Playback clock: 4:05 or 1:04:05. */
internal fun clock(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return if (seconds >= 3600) "%d:%02d:%02d".format(Locale.US, seconds / 3600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(Locale.US, seconds / 60, seconds % 60)
}

/** Length for people: "11 h 30 min". Null when unknown. */
internal fun formatLength(ms: Long): String? {
    if (ms <= 0) return null
    val minutes = (ms + 30_000) / 60_000
    if (minutes == 0L) return "Under 1 min"
    return when { minutes < 60 -> "$minutes min"; minutes % 60 == 0L -> "${minutes / 60} h"; else -> "${minutes / 60} h ${minutes % 60} min" }
}

/** File size: "412 MB", "1.4 GB". Null when unknown. */
internal fun formatBytes(bytes: Long): String? = when {
    bytes <= 0 -> null
    bytes >= 1L shl 30 -> "%.1f GB".format(Locale.US, bytes / (1024.0 * 1024 * 1024))
    bytes >= 1L shl 20 -> "%.0f MB".format(Locale.US, bytes / (1024.0 * 1024))
    bytes >= 1L shl 10 -> "%.0f KB".format(Locale.US, bytes / 1024.0)
    else -> "$bytes bytes"
}

private val isoDate = Regex("""^(\d{4})(?:-(\d{2})(?:-(\d{2}))?)?(?:[T ].*)?$""")

/** Reads an ISO date (yyyy, yyyy-MM, yyyy-MM-dd, or a longer timestamp) as year/month/day; null if it is not a real date. */
private fun parseIso(raw: String?): Triple<Int, Int?, Int?>? {
    val m = isoDate.matchEntire(raw?.trim().orEmpty()) ?: return null
    val year = m.groupValues[1].toInt()
    if (year < 1000) return null
    val month = m.groupValues[2].toIntOrNull()
    val day = m.groupValues[3].toIntOrNull()
    if (month != null && month !in 1..12) return null
    if (month != null && day != null && runCatching { LocalDate.of(year, month, day) }.isFailure) return null
    return Triple(year, month, day)
}

/** "May 4, 2019", "May 2019" or "2019", following how much the source gave. Null for anything unparseable. */
internal fun formatReleaseDate(raw: String?): String? {
    val (year, month, day) = parseIso(raw) ?: return null
    return when { month == null -> "$year"; day == null -> "${MONTHS[month - 1]} $year"; else -> "${MONTHS[month - 1]} $day, $year" }
}

/** Partial dates only count as future when their known precision is entirely after today. */
internal fun releaseIsFuture(raw: String?, today: LocalDate = LocalDate.now()): Boolean {
    val (year, month, day) = parseIso(raw) ?: return false
    return when {
        month == null -> year > today.year
        day == null -> java.time.YearMonth.of(year, month) > java.time.YearMonth.from(today)
        else -> LocalDate.of(year, month, day) > today
    }
}

/** Exact-day countdowns only; partial source dates do not imply a release day. */
internal fun releaseCountdown(raw: String?, today: LocalDate = LocalDate.now()): String? {
    val (year, month, day) = parseIso(raw) ?: return null
    if (month == null || day == null) return null
    val days = java.time.temporal.ChronoUnit.DAYS.between(today, LocalDate.of(year, month, day))
    return when {
        days <= 0 -> null
        days == 1L -> "tomorrow"
        days < 14 -> "in $days days"
        days <= 60 -> "in ${days / 7} weeks"
        else -> "in ${(days / 30.0).roundToInt()} months"
    }
}

internal fun releaseDateLabel(raw: String?, today: LocalDate = LocalDate.now()): String =
    if (releaseIsFuture(raw, today)) "Releases" else "Released"

/** Upcoming releases and releases within the previous two calendar months; unknown/older dates are omitted. */
internal fun notableRelease(raw: String?, today: LocalDate = LocalDate.now()): String? {
    val (year, month, day) = parseIso(raw) ?: return null
    if (releaseIsFuture(raw, today)) return "Releases ${formatReleaseDate(raw)}"
    if (month == null) return null
    val cutoff = today.minusMonths(2)
    if (day == null) {
        if (java.time.YearMonth.of(year, month) < java.time.YearMonth.from(cutoff)) return null
        return "Released ${MONTHS[month - 1]}" + if (year == today.year) "" else " $year"
    }
    if (LocalDate.of(year, month, day) < cutoff) return null
    return "Released ${MONTHS[month - 1]} $day" + if (year == today.year) "" else ", $year"
}

internal fun releaseYear(raw: String?): String? = parseIso(raw)?.first?.toString()

internal fun joinMeta(vararg parts: String?): String = parts.filter { !it.isNullOrBlank() }.joinToString("  ·  ")

/** Stored length, else the sum of file lengths when every file is known. 0 when unknown. */
internal fun lengthOf(book: Book): Long =
    book.durationMs.takeIf { it > 0 } ?: book.tracks.takeIf { it.isNotEmpty() && it.all { t -> t.durationMs > 0 } }?.sumOf { it.durationMs } ?: 0

internal fun sizeOf(book: Book): Long =
    book.sizeBytes.takeIf { it > 0 } ?: book.tracks.takeIf { it.isNotEmpty() && it.all { t -> t.sizeBytes > 0 } }?.sumOf { it.sizeBytes } ?: 0

/**
 * Where the listener is. The player reports position inside the current file only, so book-level numbers
 * exist only when the current file can be identified and every file length is known.
 */
internal data class ListenProgress(val fileIndex: Int?, val fileCount: Int, val fileElapsedMs: Long, val fileTotalMs: Long, val bookElapsedMs: Long?, val bookTotalMs: Long?)

internal fun listenProgress(trackDurations: List<Long>, trackNames: List<String>, currentName: String, positionMs: Long, durationMs: Long, currentIndex: Int = -1): ListenProgress {
    val count = trackDurations.size
    val index = currentIndex.takeIf { it in trackDurations.indices }
        ?: if (count == 1) 0 else trackNames.indices.filter { trackNames[it] == currentName }.singleOrNull()
    val total = durationMs.takeIf { it > 0 } ?: index?.let { trackDurations[it] } ?: 0
    val elapsed = if (total > 0) positionMs.coerceIn(0, total) else positionMs.coerceAtLeast(0)
    if (index == null) return ListenProgress(null, count, elapsed, total, null, null)
    val lengths = trackDurations.toMutableList().also { if (total > 0) it[index] = total }
    if (lengths.any { it <= 0 }) return ListenProgress(index, count, elapsed, total, null, null)
    return ListenProgress(index, count, elapsed, total, lengths.take(index).sum() + elapsed, lengths.sum())
}

/** Wall-clock time left at the current speed. */
internal fun remainingAtSpeed(remainingMs: Long, speed: Float): Long = (remainingMs.coerceAtLeast(0) / speed.coerceAtLeast(.25f)).toLong()

internal fun speedLabel(speed: Float): String = (if (speed % 1f == 0f) "%.0f" else if ((speed * 10) % 1f == 0f) "%.1f" else "%.2f").format(Locale.US, speed) + "×"
