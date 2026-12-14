package app.mybooks.playback

/** Chapter targets and session positions use the full-book clock, independent of playback speed. */
sealed interface SleepTarget {
    data class Minutes(val minutes: Int) : SleepTarget
    data class ChapterEnd(val positionMs: Long) : SleepTarget
}

@kotlinx.serialization.Serializable
data class LastSleepSession(val bookId: String, val startMs: Long, val endMs: Long, val endedAt: Long) {
    fun isFresh(now: Long): Boolean = now - endedAt in 0 until 36 * 60 * 60 * 1000L
    /** Clip only for rendering. The return action always keeps the original full-book start. */
    fun clippedTo(start: Long, end: Long): LongRange? {
        val left = maxOf(start, startMs)
        val right = minOf(end, endMs)
        return if (right > left) left..right else null
    }
}

internal const val MAX_SLEEP_CHAPTER_OPTIONS = 20

data class SleepChapterOption(
    val chaptersAhead: Int,
    val endPositionMs: Long,
    val remainingSeconds: Long,
    val chapterDurationSeconds: Long? = null,
    val title: String? = null,
)

internal fun chapterRemainingSeconds(positionMs: Long, endMs: Long?, speed: Float): Long? =
    endMs?.takeIf { it > positionMs }?.let { kotlin.math.ceil((it - positionMs) / (1000.0 * speed.coerceAtLeast(.1f))).toLong() }

internal fun buildUpcomingChapters(
    positionMs: Long,
    chapterEnds: List<Long>,
    speed: Float,
    chapterTitles: Map<Long, String> = emptyMap(),
    maxCount: Int = MAX_SLEEP_CHAPTER_OPTIONS,
): List<SleepChapterOption> {
    if (maxCount <= 0) return emptyList()
    val upcoming = chapterEnds.filter { it > positionMs }.take(maxCount)
    val result = ArrayList<SleepChapterOption>(upcoming.size)
    for ((index, endMs) in upcoming.withIndex()) {
        val remaining = chapterRemainingSeconds(positionMs, endMs, speed) ?: continue
        val prev = if (index == 0) positionMs else upcoming[index - 1]
        val chapterDuration = chapterRemainingSeconds(prev, endMs, speed)
        val title = chapterTitles[endMs]?.trim()?.takeIf { it.isNotEmpty() }
        result += SleepChapterOption(index + 1, endMs, remaining, chapterDuration, title)
    }
    return result
}

/** Records only confirmed timer pauses; snoozes retain the first start in the chain. */
internal class SleepSessionTracker {
    private var start: Pair<String, Long>? = null
    fun start(bookId: String?, positionMs: Long, snoozing: Boolean) {
        if (!snoozing || start?.first != bookId) start = bookId?.let { it to positionMs }
    }
    fun pausedByTimer(bookId: String?, positionMs: Long, now: Long): LastSleepSession? =
        start?.takeIf { it.first == bookId }?.let { LastSleepSession(it.first, it.second, positionMs.coerceAtLeast(it.second), now) }
    fun clear() { start = null }
}

/** Built only when the timeline/chapters change; polling is a single indexed lookup. */
internal class SleepBookClock(durations: List<Long>, chapters: List<AudioChapter>) {
    private val lengths: List<Long>
    private val offsets: List<Long?>
    val chapterEnds: List<Long>
    val chapterTitles: Map<Long, String>
    init {
        val chapterLengths = chapters.groupBy { it.trackIndex }.mapValues { (_, list) -> list.mapNotNull { it.endMs }.maxOrNull() }
        lengths = durations.mapIndexed { index, duration -> duration.takeIf { it > 0 } ?: chapterLengths[index] ?: 0L }
        var offset: Long? = 0L
        offsets = lengths.map { duration -> offset.also { offset = if (duration > 0) offset?.plus(duration) else null } }
        val titles = LinkedHashMap<Long, String>()
        chapterEnds = chapters.mapIndexedNotNull { index, chapter ->
            val end = chapter.endMs ?: chapters.getOrNull(index + 1)?.takeIf { it.trackIndex == chapter.trackIndex }?.startMs
                ?: lengths.getOrNull(chapter.trackIndex)?.takeIf { it > chapter.startMs }
            end?.let { offsets.getOrNull(chapter.trackIndex)?.plus(it) }?.also { boundaryMs ->
                val trimmed = chapter.title.trim()
                if (trimmed.isNotEmpty() && boundaryMs !in titles) titles[boundaryMs] = trimmed
            }
        }.distinct().sorted()
        chapterTitles = titles
    }
    fun position(track: Int, positionMs: Long): Long? = offsets.getOrNull(track)?.plus(positionMs.coerceAtLeast(0))
    /** Exact file ends stay on the preceding file for the media-clock message and history. */
    fun boundary(positionMs: Long): Pair<Int, Long>? {
        lengths.forEachIndexed { index, duration ->
            val start = offsets.getOrNull(index) ?: return null
            if (duration > 0 && positionMs > start && positionMs <= start + duration) return index to positionMs - start
        }
        return null
    }
}

/** A stopped timer at the boundary stays returnable. Only later resume/finish or a seek clears it. */
internal fun shouldClearSleepSession(session: LastSleepSession, bookId: String?, positionMs: Long,
    chapterEnds: List<Long>, seeking: Boolean, playWhenReady: Boolean, now: Long): Boolean =
    !session.isFresh(now) || (session.bookId == bookId &&
        ((seeking && positionMs > session.endMs) ||
            (playWhenReady && chapterEnds.firstOrNull { it >= session.endMs }?.let { positionMs >= it } == true)))
