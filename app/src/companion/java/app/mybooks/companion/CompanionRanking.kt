package app.mybooks.companion

import java.text.Normalizer

object CompanionRanking {
    fun rank(bookTitle: String, bookAuthor: String, illustratedResults: List<LibGenResult>, plainResults: List<LibGenResult>): List<CompanionCandidate> =
        (illustratedResults.map { it to true } + plainResults.map { it to false })
            .filter { (result, _) -> result.extension.equals("epub", true) && authorCompatible(bookAuthor, result.author) &&
                companionWorkCompatible(bookTitle, bookAuthor, result) }
            .map { (result, illustrated) -> candidate(bookTitle, result, illustrated) }
            .groupBy { it.md5.lowercase() }.values.map { versions -> versions.maxBy { it.score } }
            .sortedWith(compareByDescending<CompanionCandidate> { it.language.equals("English", true) }.thenByDescending { it.score }.thenByDescending { it.sizeBytes ?: 0 }
                .thenByDescending { it.year ?: 0 })

    internal fun candidate(title: String, result: LibGenResult, illustrated: Boolean): CompanionCandidate {
        val size = result.sizeBytes ?: parseCompanionSize(result.sizeText)
        val score = (if (illustrated) 4 else 0) +
            (if (Regex("illustrat|deluxe|annotated|collector['’]?s|definitive", RegexOption.IGNORE_CASE).containsMatchIn(result.title)) 2 else 0) +
            (if ((size ?: 0) >= 8_000_000) 2 else if ((size ?: 0) >= 4_000_000) 1 else 0) +
            (if ((result.year ?: 0) >= 2010) 1 else 0) + (if (result.language.equals("English", true)) 1 else 0) +
            (if (normalizedWords(title).isNotEmpty() && normalizedWords(result.title).contains(normalizedWords(title))) 2 else 0)
        return CompanionCandidate(result.title, result.author, result.year, result.language, result.extension, size,
            result.sizeText, result.md5, illustrated, score)
    }

    internal fun titleCompatible(requested: String, offered: String): Boolean {
        fun core(value: String) = normalizedWords(value.substringBefore(':').substringBefore(" - ").substringBefore(". ")
            .replace(Regex("\\([^)]*\\)"), "")
            .replace(Regex("(?i)\\s+(?:scans?|scanned(?:\\s+edition)?)\\s*$"), "")
            .replace(Regex("(?i)\\b(illustrated|deluxe|annotated|definitive|edition|collector['’]?s)\\b"), ""))
        val title = core(requested)
        val candidate = core(offered)
        // Omnibus titles must name the requested work explicitly, rather than share a token.
        return title.isNotEmpty() && (title == candidate ||
            offered.split(Regex("(?i)\\s+(?:and|&)\\s+|;")).any { core(it) == title })
    }

    internal fun authorCompatible(a: String, b: String): Boolean {
        fun name(value: String): List<String> {
            val ordered = if (',' in value) value.substringAfter(',') + " " + value.substringBefore(',') else value
            return normalizedWords(ordered).split(' ').filter { it.isNotEmpty() }
        }
        val left = name(a); val right = name(b)
        if (left.isEmpty() || right.isEmpty() || left.last() != right.last() || left.last().length < 2) return false
        val shorter = if (left.size <= right.size) left else right
        val longer = if (left.size <= right.size) right else left
        var position = 0
        return shorter.all { token ->
            val found = (position until longer.size).firstOrNull { index ->
                val other = longer[index]
                token == other || (minOf(token.length, other.length) == 1 && token.first() == other.first())
            }
            if (found == null) false else { position = found + 1; true }
        }
    }

}

internal fun normalizedWords(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "").lowercase(java.util.Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().replace(Regex("\\s+"), " ")
