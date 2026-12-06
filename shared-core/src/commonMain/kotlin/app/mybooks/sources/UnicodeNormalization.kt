package app.mybooks.sources

/** Canonical or compatibility decomposition; platform implementations must preserve Unicode identity. */
internal expect fun decomposeUnicode(text: String, compatibility: Boolean): String

internal expect fun replaceUnicodePattern(text: String, pattern: String, replacement: String): String
