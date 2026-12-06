package app.mybooks.sources

import java.text.Normalizer

// Search ranking and catalog identity repeatedly use these four patterns. Reuse their
// compiled regexes: Android's ICU patterns allocate native memory on every compilation.
// Regex creates a matcher per replacement, so these immutable instances can be shared.
private val unicodePatterns = listOf(
    "\\p{Mn}+",
    "[^\\p{L}\\p{N}]+",
    "\\p{M}+",
    "[^\\p{L}\\p{N}]",
).associateWith(::Regex)

internal actual fun decomposeUnicode(text: String, compatibility: Boolean): String =
    Normalizer.normalize(text, if (compatibility) Normalizer.Form.NFKD else Normalizer.Form.NFD)

internal actual fun replaceUnicodePattern(text: String, pattern: String, replacement: String): String =
    text.replace(unicodePatterns[pattern] ?: Regex(pattern), replacement)
