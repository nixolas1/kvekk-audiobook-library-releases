package app.mybooks.companion

import kotlin.math.abs

object ChapterMatcher {
    private val stopwords = setOf("the", "a", "an", "of", "and", "to", "in", "on")

    fun normalize(text: String): String = normalizedWords(text).split(' ').joinToString(" ") { token ->
        if (token.isNotEmpty() && Regex("[ivxlcdm]+").matches(token)) roman(token).toString() else token
    }.replace(Regex("^(chapter|part)\\s+(\\d+)\\s*"), "$2 ").trim()

    fun match(audioChapterTitles: List<String>, epub: EpubBook): List<AudioChapterMatch> {
        val entries = epub.toc.mapNotNull { toc ->
            epub.documents.indexOfFirst { it.href == toc.href }.takeIf { it >= 0 }?.let { toc to it }
        }
        val chapterDocs = entries.filter { chapterLike(it.first.label) }.map { it.second }.distinct().sorted()
            .ifEmpty { epub.documents.indices.toList() }.ifEmpty { listOf(0) }
        val matches = audioChapterTitles.mapIndexed { index, audio ->
            val fraction = (index + 0.5) / audioChapterTitles.size
            val expected = chapterDocs[(fraction * chapterDocs.size).toInt().coerceIn(chapterDocs.indices)]
            val best = entries.map { (toc, doc) -> Triple(toc, doc, score(audio, toc.label)) }
                .sortedWith(compareByDescending<Triple<TocEntry, Int, Float>> { it.third }.thenBy { abs(it.second - expected) }).firstOrNull()
            if (best != null && best.third >= 0.45f) AudioChapterMatch(index, audio, best.second, best.first, best.third, false)
            else AudioChapterMatch(index, audio, expected, null, best?.third ?: 0f, true)
        }
        return matches.mapIndexed { index, match ->
            if (!match.approximate) return@mapIndexed match
            val before = matches.take(index).lastOrNull { !it.approximate }
            val after = matches.drop(index + 1).firstOrNull { !it.approximate }
            val low = before?.docIndex ?: chapterDocs.first()
            val high = after?.docIndex ?: chapterDocs.last()
            val target = if (before != null && after != null && before.docIndex <= after.docIndex) {
                before.docIndex + (index - before.index).toDouble() / (after.index - before.index) * (after.docIndex - before.docIndex)
            } else match.docIndex.toDouble()
            val bounded = target.coerceIn(minOf(low, high).toDouble(), maxOf(low, high).toDouble())
            match.copy(docIndex = chapterDocs.minBy { abs(it - bounded) })
        }
    }

    internal fun score(audio: String, label: String): Float {
        val a = normalize(audio)
        val b = normalize(label)
        if (a.isBlank() || b.isBlank()) return 0f
        if (a == b) return 1f
        val an = a.substringBefore(' ').toIntOrNull()
        val bn = b.substringBefore(' ').toIntOrNull()
        if (an != null && bn != null && an != bn) return 0f
        val left = a.split(' ').filterNot { it in stopwords }.toSet()
        val right = b.split(' ').filterNot { it in stopwords }.toSet()
        if (left.isEmpty() || right.isEmpty()) return 0f
        val jaccard = left.intersect(right).size.toFloat() / left.union(right).size
        return jaccard * 0.7f + if (left.containsAll(right) || right.containsAll(left)) 0.3f else 0f
    }

    private fun roman(text: String): Int {
        val values = mapOf('i' to 1, 'v' to 5, 'x' to 10, 'l' to 50, 'c' to 100, 'd' to 500, 'm' to 1000)
        var result = 0
        var previous = 0
        for (char in text.reversed()) {
            val value = values.getValue(char)
            result += if (value < previous) -value else value
            previous = value
        }
        return result
    }
}

object CompanionProximity {
    fun nearby(epub: EpubBook, docIndex: Int): List<EpubIllustration> = epub.illustrations
        .filter { it.kind != IllustrationKind.DECORATION }
        .sortedWith(compareBy<EpubIllustration> { abs(it.docIndex.toLong() - docIndex.toLong()) }.thenBy { it.orderInDoc })
}
