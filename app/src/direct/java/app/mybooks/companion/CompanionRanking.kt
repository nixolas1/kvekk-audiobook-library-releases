package app.mybooks.companion

import java.text.Normalizer

object CompanionRanking {
    fun rank(bookTitle: String, bookAuthor: String, illustratedResults: List<LibGenResult>, plainResults: List<LibGenResult>): List<CompanionCandidate> =
        (illustratedResults.map { candidate(bookTitle, it, true) } + plainResults.map { candidate(bookTitle, it, false) })
            .filter { it.extension.equals("epub", true) && authorCompatible(bookAuthor, it.author) }
            .groupBy { it.md5.lowercase() }.values.map { versions -> versions.maxBy { it.score } }
            .sortedWith(compareByDescending<CompanionCandidate> { it.score }.thenByDescending { it.sizeBytes ?: 0 }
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

    internal fun authorCompatible(a: String, b: String): Boolean = authorTokens(a).intersect(authorTokens(b)).isNotEmpty()
    private fun authorTokens(text: String) = normalizedWords(text).split(' ').filter { it.length > 1 }.toSet()
}

internal fun normalizedWords(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "").lowercase(java.util.Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().replace(Regex("\\s+"), " ")
