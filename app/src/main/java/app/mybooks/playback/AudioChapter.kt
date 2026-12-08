package app.mybooks.playback

import kotlin.math.abs

/**
 * One chapter of a book. [trackIndex] is the playlist item (audio file) it lives in and times are relative to that file,
 * so one-MP3-per-chapter books and embedded-chapter M4Bs share one model. [endMs] is exclusive; null = unknown.
 */
data class AudioChapter(val title: String, val trackIndex: Int, val startMs: Long, val endMs: Long?) {
    val durationMs: Long? get() = endMs?.let { (it - startMs).coerceAtLeast(0) }
}

/** A chapter exactly as found in a file, before it is validated. */
@kotlinx.serialization.Serializable
data class RawChapter(val title: String?, val startMs: Long, val endMs: Long?) {
    companion object {
        /** Accepts ffprobe's chapter fields; `start_time`/`end_time` (seconds) win over raw ticks in `time_base`. */
        fun fromFfprobe(startTime: String?, endTime: String?, start: Long?, end: Long?, timeBase: String?, title: String?): RawChapter? {
            val startMs = ChapterBuilder.parseSeconds(startTime) ?: ChapterBuilder.ticksToMs(start, timeBase) ?: return null
            val endMs = ChapterBuilder.parseSeconds(endTime) ?: ChapterBuilder.ticksToMs(end, timeBase)
            return RawChapter(title, startMs, endMs)
        }
    }
}

/** Builds validated chapter lists. Pure so the rules can be unit-tested without a device. */
object ChapterBuilder {
    const val MAX_CHAPTERS_PER_FILE = 5000
    const val MAX_TITLE_LENGTH = 200
    private const val MAX_SECONDS = 366.0 * 24 * 3600

    fun parseSeconds(value: String?): Long? {
        val seconds = value?.trim()?.takeIf { it.isNotEmpty() }?.toDoubleOrNull() ?: return null
        if (!seconds.isFinite() || abs(seconds) > MAX_SECONDS) return null
        return Math.round(seconds * 1000)
    }

    fun ticksToMs(ticks: Long?, timeBase: String?): Long? {
        if (ticks == null) return null
        val (num, den) = timeBase?.split('/')?.takeIf { it.size == 2 }?.let { (n, d) -> (n.trim().toDoubleOrNull() ?: return null) to (d.trim().toDoubleOrNull() ?: return null) } ?: return null
        if (num <= 0 || den <= 0) return null
        val seconds = ticks * num / den
        return if (seconds.isFinite() && abs(seconds) <= MAX_SECONDS) Math.round(seconds * 1000) else null
    }

    /** Printable single-line title, bounded in length; blank when nothing usable is left. */
    fun cleanTitle(title: String?): String {
        if (title == null) return ""
        val sb = StringBuilder()
        var space = false
        for (ch in title) {
            if (ch.isISOControl() || ch.isWhitespace() || ch == '\u00A0' || ch == '\uFEFF') space = sb.isNotEmpty()
            else { if (space) sb.append(' '); space = false; sb.append(ch) }
        }
        if (sb.length > MAX_TITLE_LENGTH) {
            sb.setLength(MAX_TITLE_LENGTH)
            if (sb.last().isHighSurrogate()) sb.setLength(sb.length - 1)
            while (sb.isNotEmpty() && sb.last() == ' ') sb.setLength(sb.length - 1)
        }
        return sb.toString()
    }

    /** File name without a short extension: "Chapter 1.mp3" -> "Chapter 1". */
    fun fileTitle(fileName: String): String {
        val name = cleanTitle(fileName.substringAfterLast('/'))
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && name.length - dot - 1 in 1..5 && name.substring(dot + 1).all { it.isLetterOrDigit() }) name.substring(0, dot).trim() else name
    }

    /**
     * Chapters of one file. The result always covers the whole file starting at 0: an embedded list is sorted, deduped by start
     * and clamped to [durationMs] (when known); each chapter ends where the next begins. With no usable embedded chapters the
     * file itself is one chapter named after the file. Titles may be blank here; [assemble] numbers them.
     */
    fun forFile(trackIndex: Int, fileName: String, durationMs: Long?, raw: List<RawChapter>): List<AudioChapter> {
        val duration = durationMs?.takeIf { it > 0 }
        val sorted = raw.asSequence()
            .map { RawChapter(it.title, it.startMs.coerceAtLeast(0), it.endMs?.takeIf { end -> end > it.startMs.coerceAtLeast(0) }) }
            .filter { duration == null || it.startMs < duration }
            .sortedBy { it.startMs }.toList()
        val unique = ArrayList<RawChapter>(sorted.size)
        for (chapter in sorted) {
            val last = unique.lastOrNull()
            if (last != null && last.startMs == chapter.startMs) {
                if (cleanTitle(last.title).isEmpty() && cleanTitle(chapter.title).isNotEmpty()) unique[unique.lastIndex] = last.copy(title = chapter.title)
            } else unique += chapter
            if (unique.size >= MAX_CHAPTERS_PER_FILE) break
        }
        if (unique.isEmpty()) return listOf(AudioChapter(fileTitle(fileName), trackIndex, 0, duration))
        return unique.mapIndexed { i, chapter ->
            val end = if (i < unique.lastIndex) unique[i + 1].startMs else duration ?: chapter.endMs
            val title = cleanTitle(chapter.title).ifEmpty { if (unique.size == 1) fileTitle(fileName) else "" }
            AudioChapter(title, trackIndex, if (i == 0) 0 else chapter.startMs, end)
        }
    }

    /** Orders chapters by file then time and gives untitled ones a "Chapter N" name by position in the book. */
    fun assemble(chapters: List<AudioChapter>): List<AudioChapter> =
        chapters.sortedWith(compareBy({ it.trackIndex }, { it.startMs }))
            .mapIndexed { i, c -> if (c.title.isBlank()) c.copy(title = "Chapter ${i + 1}") else c }
}

/** Chapter lookups for the playback controls. All chapter indices refer to the list of the whole book. */
object ChapterNavigation {
    /** "Previous" restarts the current chapter when it has been playing at least this long. */
    const val RESTART_THRESHOLD_MS = 3000L

    /** Chapter containing the position, or -1 when the file has no chapters. Past the last known end stays on the last chapter. */
    fun indexAt(chapters: List<AudioChapter>, trackIndex: Int, positionMs: Long): Int {
        var found = -1
        for (i in chapters.indices) {
            val c = chapters[i]
            if (c.trackIndex != trackIndex) { if (found >= 0) break else continue }
            if (found < 0 || c.startMs <= positionMs) found = i else break
        }
        return found
    }

    fun previousTarget(chapters: List<AudioChapter>, trackIndex: Int, positionMs: Long): Int {
        val index = indexAt(chapters, trackIndex, positionMs)
        if (index < 0) return -1
        return if (positionMs - chapters[index].startMs >= RESTART_THRESHOLD_MS || index == 0) index else index - 1
    }

    /** -1 when the current chapter is the last one. */
    fun nextTarget(chapters: List<AudioChapter>, trackIndex: Int, positionMs: Long): Int {
        val index = indexAt(chapters, trackIndex, positionMs)
        return if (index >= 0 && index + 1 < chapters.size) index + 1 else -1
    }

    /** Lets the player's own duration complete the unknown end of the file's last chapter. Returns the same list when nothing changes. */
    fun withKnownEnd(chapters: List<AudioChapter>, trackIndex: Int, durationMs: Long): List<AudioChapter> {
        if (durationMs <= 0) return chapters
        val last = chapters.indexOfLast { it.trackIndex == trackIndex }
        if (last < 0 || chapters[last].endMs != null || durationMs <= chapters[last].startMs) return chapters
        return chapters.toMutableList().also { it[last] = it[last].copy(endMs = durationMs) }
    }
}
