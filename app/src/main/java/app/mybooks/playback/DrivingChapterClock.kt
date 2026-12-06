package app.mybooks.playback

/** Presentation only: source positions and durable progress always remain track-relative. */
internal data class DrivingChapterClock(val trackIndex: Int, val startMs: Long, val endMs: Long,
    val positionMs: Long, val bookPercent: Int?) {
    val durationMs: Long get() = endMs - startMs
    fun trackPosition(chapterPositionMs: Long): Long = startMs + chapterPositionMs.coerceIn(0, durationMs)
}

internal fun drivingChapterClock(chapter: AudioChapter, trackIndex: Int, trackPositionMs: Long,
    trackDurationMs: Long, trackDurations: List<Long>, nextChapterStartMs: Long? = null): DrivingChapterClock? {
    if (chapter.trackIndex != trackIndex) return null
    val end = chapter.endMs ?: nextChapterStartMs?.takeIf { it > chapter.startMs }
        ?: trackDurationMs.takeIf { it > chapter.startMs } ?: return null
    if (chapter.startMs < 0 || end <= chapter.startMs) return null
    val position = (trackPositionMs - chapter.startMs).coerceIn(0, end - chapter.startMs)
    val durations = trackDurations.mapIndexed { index, duration ->
        if (index == trackIndex && trackDurationMs > 0) trackDurationMs else duration
    }
    val percent = if (trackIndex in durations.indices && durations.all { it > 0 }) {
        val total = durations.sumOf { it.toDouble() }
        val elapsed = durations.take(trackIndex).sumOf { it.toDouble() } + trackPositionMs.coerceIn(0, durations[trackIndex])
        ((elapsed / total) * 100).toInt().coerceIn(0, 100)
    } else null
    return DrivingChapterClock(trackIndex, chapter.startMs, end, position, percent)
}
