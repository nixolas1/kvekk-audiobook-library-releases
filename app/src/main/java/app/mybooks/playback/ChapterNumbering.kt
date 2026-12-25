package app.mybooks.playback

import java.util.Locale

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
private val timestampTitle = Regex("""\d{1,2}(?::\d{2})+""")
private val structuralChapterTitle = Regex(
    """(?i)(?:chapter|part|book|volume|act|section)(?:[\s_-]*\d+|[\s_-]+(?=[ivxlc]+$)(?:xc|xl|l?x{0,3})(?:ix|iv|v?i{0,3}))?"""
)
private val repeatedChapterTitle = Regex("""^(.+?)(?:\s*[-–—_:]\s*|\s+)(\d+)$""")
private val repeatedLeadingChapterTitle = Regex("""^(\d+)(?:\s*[-–—_:.]\s*|\s+)(.+?)$""")
private val repeatedPartTitle = Regex("""(?i)^(.+?)[\s_–—:-]+(part|chapter|book|volume|act|section)[\s_-]*(\d+)(?:~\d+)?$""")

private val namedSectionHeadings = setOf(
    "interlude", "prologue", "epilogue", "appendix", "afterword",
    "foreword", "preface", "opening credits", "end credits",
    "credits", "acknowledgments", "acknowledgements",
)

private fun isLikelyYearHeading(rawNumber: String, number: Int): Boolean =
    rawNumber.length == 4 && !rawNumber.startsWith('0') && number in 1000..2999

/** Repeated filename stems are display noise; named openers, endings and subtitles remain intact. */
internal fun readableChapterTitles(chapters: List<AudioChapter>): List<AudioChapter> {
    if (chapters.isEmpty()) return chapters
    val trimmed = chapters.map { it.title.trim() }
    val normalizedRaw = trimmed.map { it.lowercase(Locale.ROOT) }

    val parts = trimmed.map { repeatedPartTitle.matchEntire(it) }
    val repeatedPartPrefixes = parts.filterNotNull().groupingBy {
        it.groupValues[1].trim().lowercase(Locale.ROOT)
    }.eachCount().filterValues { it > 1 }.keys

    val pureNumbers = trimmed.map { raw -> raw.takeIf { numericChapterTitle.matches(it) }?.toIntOrNull() }
    val allowPureNumbers = pureNumbers.filterNotNull().let { nums -> nums.size == 1 || nums.distinct().size > 1 }

    val trailingMatches = trimmed.map { raw ->
        if (timestampTitle.matches(raw)) null else repeatedChapterTitle.matchEntire(raw)
    }
    val repeatedPrefixes = trailingMatches.mapNotNull { match ->
        val number = match?.groupValues?.get(2)?.toIntOrNull() ?: return@mapNotNull null
        match.groupValues[1].trim().lowercase(Locale.ROOT) to number
    }.groupBy({ it.first }, { it.second })
        .filter { (prefix, numbers) -> !structuralChapterTitle.matches(prefix) && numbers.distinct().size > 1 }
        .keys

    val leadingMatches = trimmed.map { raw ->
        if (timestampTitle.matches(raw)) null else repeatedLeadingChapterTitle.matchEntire(raw)
    }
    val repeatedSuffixes = leadingMatches.mapNotNull { match ->
        val rawNumber = match?.groupValues?.get(1) ?: return@mapNotNull null
        val number = rawNumber.toIntOrNull() ?: return@mapNotNull null
        val suffix = match.groupValues[2].trim().lowercase(Locale.ROOT)
        Triple(suffix, rawNumber, number)
    }.groupBy { it.first }
        .filter { (suffix, items) ->
            !structuralChapterTitle.matches(suffix) &&
                items.map { it.third }.distinct().size > 1 &&
                !(items.all { isLikelyYearHeading(it.second, it.third) } && items.minOf { it.third } > chapters.size)
        }.keys

    val partTitles = parts.map { match ->
        match?.takeIf { it.groupValues[1].trim().lowercase(Locale.ROOT) in repeatedPartPrefixes }?.let {
            it.groupValues[3].toIntOrNull()?.let { number ->
                val label = it.groupValues[2].lowercase(Locale.ROOT).replaceFirstChar { ch -> ch.uppercaseChar() }
                "$label $number"
            }
        }
    }
    // Zero is a valid source index (often opening credits); never silently renumber it to one.
    val patternTitles = chapters.indices.map { index ->
        partTitles[index] ?: run {
            val number = pureNumbers[index]?.takeIf { allowPureNumbers }
                ?: trailingMatches[index]?.takeIf {
                    it.groupValues[1].trim().lowercase(Locale.ROOT) in repeatedPrefixes
                }?.groupValues?.get(2)?.toIntOrNull()
                ?: leadingMatches[index]?.takeIf {
                    it.groupValues[2].trim().lowercase(Locale.ROOT) in repeatedSuffixes
                }?.groupValues?.get(1)?.toIntOrNull()
            number?.let { "Chapter $it" }
        }
    }

    val repeatedIdenticalTitles = chapters.indices
        .filter { index ->
            val key = normalizedRaw[index]
            patternTitles[index] == null &&
                key.isNotEmpty() &&
                !structuralChapterTitle.matches(trimmed[index]) &&
                key !in namedSectionHeadings
        }
        .groupingBy { index -> normalizedRaw[index] }
        .eachCount()
        .filterValues { count -> count > 1 && count * 2 > chapters.size }
        .keys

    val reservedTitles = chapters.indices
        .filter { index -> patternTitles[index] != null || normalizedRaw[index] !in repeatedIdenticalTitles }
        .mapTo(mutableSetOf()) { index -> (patternTitles[index] ?: trimmed[index]).lowercase(Locale.ROOT) }

    val usedTitles = mutableMapOf<String, Int>()
    var nextSequentialChapter = 1
    var changed = false
    val display = chapters.mapIndexed { index, chapter ->
        val patternTitle = patternTitles[index]
        val title = when {
            patternTitle != null -> {
                val key = patternTitle.lowercase(Locale.ROOT)
                val occurrence = (usedTitles[key] ?: 0) + 1
                usedTitles[key] = occurrence
                if (occurrence > 1) "$patternTitle ($occurrence)" else patternTitle
            }
            normalizedRaw[index] in repeatedIdenticalTitles -> {
                while ("chapter $nextSequentialChapter" in reservedTitles) {
                    nextSequentialChapter++
                }
                val candidate = "Chapter $nextSequentialChapter"
                val key = candidate.lowercase(Locale.ROOT)
                reservedTitles += key
                usedTitles[key] = 1
                nextSequentialChapter++
                candidate
            }
            else -> {
                val key = normalizedRaw[index]
                usedTitles[key] = (usedTitles[key] ?: 0) + 1
                chapter.title
            }
        }
        if (title != chapter.title) changed = true
        if (title == chapter.title) chapter else chapter.copy(title = title)
    }
    return if (changed) display else chapters
}
