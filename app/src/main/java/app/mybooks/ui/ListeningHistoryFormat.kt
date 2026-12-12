package app.mybooks.ui

import app.mybooks.data.Book
import app.mybooks.playback.HistoryPosition
import app.mybooks.playback.ListeningEvent
import app.mybooks.playback.AudioChapter
import app.mybooks.playback.ChapterNavigation
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.abs

private val chapterNumber = Regex("^(?:chapter|ch\\.?)\\s*[#:]?\\s*(\\d+(?:\\.\\d+)?)(?=\\s|[:.\\-–—]|$)", RegexOption.IGNORE_CASE)
private val leadingNumber = Regex("^(\\d+(?:\\.\\d+)?)(?=\\s*[:.\\-–—]|$)")

internal fun historyChapter(position: HistoryPosition): String {
    val title = position.chapter.trim()
    val number = chapterNumber.find(title)?.groupValues?.get(1) ?: leadingNumber.find(title)?.groupValues?.get(1)
    return number?.let { "Chapter $it" } ?: title.ifBlank { "File ${position.trackIndex + 1}" }
}

/** Only crossed files need known lengths; unrelated unknown files must not hide a valid delta. */
internal fun historySeekDelta(event: ListeningEvent, book: Book): Long? {
    val before = event.before ?: return null
    if (before.trackIndex !in book.tracks.indices || event.trackIndex !in book.tracks.indices) return null
    if (before.trackIndex == event.trackIndex) return event.positionMs - before.positionMs
    val from = minOf(before.trackIndex, event.trackIndex)
    val to = maxOf(before.trackIndex, event.trackIndex)
    val lengths = book.tracks.subList(from, to).map { it.durationMs }
    if (lengths.any { it <= 0 }) return null
    val offset = lengths.sum() * if (event.trackIndex > before.trackIndex) 1 else -1
    return offset + event.positionMs - before.positionMs
}

internal fun historyDeltaLabel(deltaMs: Long): String {
    val seconds = abs(deltaMs) / 1000
    val sign = if (deltaMs < 0) "−" else "+"
    if (seconds == 0L) return if (deltaMs == 0L) "0s" else "${sign}<1s"
    val parts = buildList {
        if (seconds >= 3600) add("${seconds / 3600}h")
        if (seconds % 3600 >= 60) add("${seconds % 3600 / 60}m")
        if (seconds % 60 != 0L) add("${seconds % 60}s")
    }
    return sign + parts.joinToString(" ")
}

internal enum class HistoryReturnDirection { BACK, FORWARD, CHAPTER, HERE }

internal data class HistoryReturnLabel(val text: String, val direction: HistoryReturnDirection)

internal fun historyVisibleEvent(event: ListeningEvent): Boolean = !event.action.equals("Chapter changed", ignoreCase = true)

/** Describe the saved destination relative to playback now, not relative to the original action. */
internal fun historyReturnLabel(destination: HistoryPosition, current: HistoryPosition, chapters: List<AudioChapter>): HistoryReturnLabel {
    val targetChapter = ChapterNavigation.indexAt(chapters, destination.trackIndex, destination.positionMs)
    val currentChapter = ChapterNavigation.indexAt(chapters, current.trackIndex, current.positionMs)
    val sameChapter = destination.trackIndex == current.trackIndex && if (targetChapter >= 0 && currentChapter >= 0) {
        targetChapter == currentChapter
    } else destination.chapter == current.chapter
    if (sameChapter) {
        val delta = destination.positionMs - current.positionMs
        return when {
            delta < 0 -> HistoryReturnLabel("Rewind ${historyDeltaLabel(delta).removePrefix("−")}", HistoryReturnDirection.BACK)
            delta > 0 -> HistoryReturnLabel("Forward ${historyDeltaLabel(delta).removePrefix("+")}", HistoryReturnDirection.FORWARD)
            else -> HistoryReturnLabel("Here", HistoryReturnDirection.HERE)
        }
    }
    val chapter = chapters.getOrNull(targetChapter)
    val localTime = chapter?.let { clock((destination.positionMs - it.startMs).coerceAtLeast(0)) }
    val title = historyChapter(destination.copy(chapter = chapter?.title ?: destination.chapter))
    // Without chapter boundaries the stored position is a file time, not a chapter time.
    val time = localTime ?: "file time ${clock(destination.positionMs)}"
    return HistoryReturnLabel("$title · $time", HistoryReturnDirection.CHAPTER)
}

/** Dates are section labels, never repeated on every row; today needs no date label. */
internal fun historyDateHeading(timestamp: Long, previousTimestamp: Long?, today: LocalDate, zone: ZoneId): LocalDate? {
    val day = Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate()
    val previousDay = previousTimestamp?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
    return day.takeIf { it != today && it != previousDay }
}

internal data class HistorySessionGroup(val events: List<ListeningEvent>)

internal fun historyActionLabel(action: String): String = when (action) {
    "Started" -> "Started listening"
    "Resumed" -> "Resumed listening"
    "Seek" -> "Moved playback"
    "Skip back" -> "Skipped back"
    "Skip forward" -> "Skipped forward"
    "Chapter selected" -> "Changed chapter"
    "Restored from history" -> "Returned to saved position"
    "Stopped by sleep timer" -> "Sleep timer ended"
    "Finished" -> "Finished listening"
    else -> action
}

private fun historyDayPart(hour: Int): String = when (hour) {
    in 5..11 -> "morning"
    in 12..16 -> "afternoon"
    in 17..20 -> "evening"
    else -> "night"
}

/** Visual journal groups, not measured playback sessions. Input order is never sorted by wall clock. */
internal fun historySessionGroups(newestFirst: List<ListeningEvent>, zone: ZoneId): List<HistorySessionGroup> {
    val groups = mutableListOf<MutableList<ListeningEvent>>()
    newestFirst.filter(::historyVisibleEvent).asReversed().forEach { event ->
        val previous = groups.lastOrNull()?.lastOrNull()
        val gap = previous?.let { event.occurredAt - it.occurredAt } ?: 0
        val stopped = previous?.action?.let { action ->
            action.equals("Paused", true) || action.contains("Stopped", true) || action.contains("Finished", true)
        } == true
        // A long play remains one group across midnight/dayparts. Only recorded idle boundaries split it.
        val startsNew = event.action.equals("Started", true) || (stopped && gap > 30 * 60_000L)
        if (previous == null || startsNew) groups.add(mutableListOf(event)) else groups.last().add(event)
    }
    return groups.asReversed().map { HistorySessionGroup(it.asReversed().toList()) }
}

internal fun historySessionHeading(timestamp: Long, today: LocalDate, zone: ZoneId): String {
    val local = Instant.ofEpochMilli(timestamp).atZone(zone)
    val part = historyDayPart(local.hour)
    return when (local.toLocalDate()) {
        today -> if (local.hour < 5) "Early this morning" else if (part == "night") "Tonight" else "This $part"
        today.minusDays(1) -> if (local.hour < 5) "Yesterday before dawn" else if (part == "night") "Last night" else "Yesterday $part"
        else -> "${DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(local)} · $part"
    }
}

/** Saved chapter boundaries make chapter-local times truthful; unknown boundaries stay file times. */
internal fun historyPositionLabel(position: HistoryPosition, chapters: List<AudioChapter>): String {
    val chapter = chapters.getOrNull(ChapterNavigation.indexAt(chapters, position.trackIndex, position.positionMs))
    return if (chapter != null) "${historyChapter(position.copy(chapter = chapter.title))} · ${clock((position.positionMs - chapter.startMs).coerceAtLeast(0))}"
    else "${historyChapter(position)} · file time ${clock(position.positionMs)}"
}
