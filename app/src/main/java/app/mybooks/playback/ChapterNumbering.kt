package app.mybooks.playback

/** A local display preference; raw chapter identity and playback boundaries never change. */
data class ChapterNumbering(val introCount: Int = 0) {
    val enabled: Boolean get() = introCount > 0
    fun bounded(size: Int) = copy(introCount = introCount.coerceIn(0, (size - 1).coerceAtLeast(0)))
    fun gutter(index: Int): String = if (!enabled) "${index + 1}" else if (index < introCount) "—" else "${index - introCount + 1}"
    fun project(chapters: List<AudioChapter>): List<AudioChapter> {
        val count = bounded(chapters.size).introCount
        if (count == 0) return readableChapterTitles(chapters)
        return chapters.mapIndexed { index, chapter ->
            chapter.copy(title = if (index < count) "Intro ${index + 1}" else "Chapter ${index - count + 1}")
        }
    }
}

/** Cache by raw-list identity: position polling does not allocate another chapter list. */
internal class ChapterNumberingProjection {
    private var bookId: String? = null
    private var raw: List<AudioChapter>? = null
    private var config = ChapterNumbering()
    private var result: List<AudioChapter> = emptyList()
    fun project(book: String?, chapters: List<AudioChapter>, numbering: ChapterNumbering): List<AudioChapter> {
        if (bookId != book || raw !== chapters || config != numbering) {
            bookId = book; raw = chapters; config = numbering
            result = numbering.project(chapters)
        }
        return result
    }
}

private val numericChapterTitle = Regex("""\d+""")
private val structuralChapterTitle = Regex("""(?i)(?:chapter|part|book|volume|act|section)\s*\d*""")
private val repeatedChapterTitle = Regex("""^(.+?)(?:\s*[-–—_:]\s*|\s+)(\d+)$""")

private val repeatedPartTitle = Regex("""(?i)^(.+?)[\s_–—:-]+(part|chapter|book|volume|act|section)[\s_-]*(\d+)(?:~\d+)?$""")

/** Repeated filename stems are display noise; named openers, endings and subtitles remain intact. */
internal fun readableChapterTitles(chapters: List<AudioChapter>): List<AudioChapter> {
    val parts = chapters.map { repeatedPartTitle.matchEntire(it.title.trim()) }
    val repeatedPartPrefixes = parts.filterNotNull().groupingBy {
        it.groupValues[1].trim().lowercase(java.util.Locale.ROOT)
    }.eachCount().filterValues { it > 1 }.keys
    val usedTitles = mutableMapOf<String, Int>()
    val matches = chapters.map { repeatedChapterTitle.matchEntire(it.title.trim()) }
    val repeatedPrefixes = matches.filterNotNull().groupingBy {
        it.groupValues[1].trim().lowercase(java.util.Locale.ROOT)
    }.eachCount().filter { (prefix, count) -> count > 1 && !structuralChapterTitle.matches(prefix) }.keys
    var changed = false
    val display = chapters.mapIndexed { index, chapter ->
        val raw = chapter.title.trim()
        val match = matches[index]
        val numeric = raw.takeIf { numericChapterTitle.matches(it) }
            ?: match?.takeIf {
                it.groupValues[1].trim().lowercase(java.util.Locale.ROOT) in repeatedPrefixes
            }?.groupValues?.get(2)
        // Zero is a valid source index (often opening credits); never silently renumber it to one.
        val part = parts[index]?.takeIf {
            it.groupValues[1].trim().lowercase(java.util.Locale.ROOT) in repeatedPartPrefixes
        }
        val partTitle = part?.let { match ->
            match.groupValues[3].toIntOrNull()?.let { number ->
                val label = match.groupValues[2].lowercase(java.util.Locale.ROOT).replaceFirstChar { it.uppercaseChar() }
                "$label $number"
            }
        }
        val baseTitle = partTitle ?: numeric?.toIntOrNull()?.let { "Chapter $it" } ?: chapter.title
        val occurrence = (usedTitles[baseTitle] ?: 0) + 1
        usedTitles[baseTitle] = occurrence
        val title = if (partTitle != null && occurrence > 1) "$baseTitle ($occurrence)" else baseTitle
        if (title != chapter.title) changed = true
        if (title == chapter.title) chapter else chapter.copy(title = title)
    }
    return if (changed) display else chapters
}
