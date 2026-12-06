package app.mybooks.ui

import app.mybooks.playback.AudioChapter

// Pure chapter maths for the player. The player state reports position/duration of the current file only, so everything
// chapter- or book-level is derived here, and anything that cannot be known reliably comes back null so the UI omits it.

/** Within this much of the chapter start, "previous" goes to the earlier chapter; past it, it restarts the current one. */
internal const val RESTART_THRESHOLD_MS = 3_000L
private const val BOUNDS_TOLERANCE_MS = 1_500L

internal data class ChapterView(val index: Int, val count: Int, val title: String, val startMs: Long, val endMs: Long?, val elapsedMs: Long) {
    val durationMs: Long? get() = endMs?.let { (it - startMs).coerceAtLeast(0) }?.takeIf { it > 0 }
    val remainingMs: Long? get() = durationMs?.let { (it - elapsedMs).coerceAtLeast(0) }
}

internal fun chapterTitle(chapters: List<AudioChapter>, index: Int): String = chapters.getOrNull(index)?.title?.trim()?.ifBlank { "Chapter ${index + 1}" }.orEmpty()

/** End of a chapter inside its file: its own end, else the next chapter's start in the same file, else the file length. */
internal fun chapterEnd(chapters: List<AudioChapter>, index: Int, fileLengthMs: Long?): Long? {
    val c = chapters.getOrNull(index) ?: return null
    return c.endMs?.takeIf { it > c.startMs }
        ?: chapters.getOrNull(index + 1)?.takeIf { it.trackIndex == c.trackIndex && it.startMs > c.startMs }?.startMs
        ?: fileLengthMs?.takeIf { it > c.startMs }
}

/** The chapter being played, or null when the backend's index does not match the file and position (so the UI falls back to the whole file). */
internal fun currentChapter(chapters: List<AudioChapter>, index: Int, trackIndex: Int, positionMs: Long, fileDurationMs: Long): ChapterView? {
    val c = chapters.getOrNull(index) ?: return null
    if (trackIndex >= 0 && c.trackIndex != trackIndex) return null
    val end = chapterEnd(chapters, index, fileDurationMs.takeIf { it > 0 })
    if (positionMs < c.startMs - BOUNDS_TOLERANCE_MS || (end != null && positionMs > end + BOUNDS_TOLERANCE_MS)) return null
    val elapsed = (positionMs - c.startMs).coerceAtLeast(0).let { if (end != null) it.coerceAtMost(end - c.startMs) else it }
    return ChapterView(index, chapters.size, chapterTitle(chapters, index), c.startMs, end, elapsed)
}

/** Target chapter for "previous": restart the current one once past the threshold, else the one before; null at the very start. */
internal fun previousChapterTarget(view: ChapterView): Int? = when {
    view.elapsedMs >= RESTART_THRESHOLD_MS -> view.index
    view.index > 0 -> view.index - 1
    else -> null
}

internal fun hasNextChapter(view: ChapterView): Boolean = view.index < view.count - 1

/**
 * Length of every file, known or null: the current file's live duration, else the stored one, else the largest chapter end
 * (only trusted when the file's last chapter has an explicit end).
 */
internal fun fileLengths(chapters: List<AudioChapter>, trackDurations: List<Long>, currentTrack: Int, currentDurationMs: Long): List<Long?> {
    val count = maxOf(trackDurations.size, (chapters.maxOfOrNull { it.trackIndex } ?: -1) + 1, currentTrack + 1)
    return List(count) { i ->
        currentDurationMs.takeIf { i == currentTrack && it > 0 }
            ?: trackDurations.getOrNull(i)?.takeIf { it > 0 }
            ?: chapters.filter { it.trackIndex == i }.takeIf { list -> list.isNotEmpty() && list.last().endMs != null }?.mapNotNull { it.endMs }?.maxOrNull()
    }
}

internal data class BookClock(val elapsedMs: Long?, val totalMs: Long?)

internal fun bookClock(lengths: List<Long?>, trackIndex: Int, positionMs: Long): BookClock {
    if (lengths.isEmpty()) return BookClock(null, null)
    val total = lengths.takeIf { l -> l.all { it != null } }?.sumOf { it!! }
    val before = if (trackIndex in lengths.indices) lengths.take(trackIndex).takeIf { l -> l.all { it != null } }?.sumOf { it!! } else null
    val elapsed = before?.let { it + positionMs.coerceAtLeast(0).let { p -> lengths[trackIndex]?.let { len -> p.coerceAtMost(len) } ?: p } }
    return BookClock(elapsed, total)
}

internal data class ChapterRow(val index: Int, val title: String, val durationMs: Long?, val startMs: Long, val trackIndex: Int, val bookStartMs: Long?)

internal fun chapterRows(chapters: List<AudioChapter>, lengths: List<Long?>): List<ChapterRow> = chapters.mapIndexed { i, c ->
    val end = chapterEnd(chapters, i, lengths.getOrNull(c.trackIndex))
    val before = if (c.trackIndex in lengths.indices) lengths.take(c.trackIndex).takeIf { l -> l.all { it != null } }?.sumOf { it!! } else null
    ChapterRow(i, chapterTitle(chapters, i), end?.let { it - c.startMs }?.takeIf { it > 0 }, c.startMs, c.trackIndex, before?.let { it + c.startMs })
}

/** Slider time is chapter-relative when a chapter is visible; playback seeks within the file. */
internal fun scrubberSeekPosition(relativeMs: Long, chapter: ChapterView?, durationMs: Long): Long =
    (chapter?.startMs ?: 0L) + relativeMs.coerceIn(0L, durationMs.coerceAtLeast(0L))

/** Resolve the stored full-book timer start only when all preceding file lengths are known. */
internal fun sleepReturnPosition(lengths: List<Long?>, absoluteMs: Long): Pair<Int, Long>? {
    var remaining = absoluteMs.coerceAtLeast(0)
    lengths.forEachIndexed { index, length ->
        val duration = length?.takeIf { it > 0 } ?: return null
        if (remaining < duration || index == lengths.lastIndex) return index to remaining.coerceAtMost(duration)
        remaining -= duration
    }
    return null
}
