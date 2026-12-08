package app.mybooks.sources

private val authorSuffix = Regex("\\s*(?:[-–—:]\\s*|[(\\[]\\s*)author\\s*[)\\]]?\\s*$", RegexOption.IGNORE_CASE)

/** Drops a trailing "- Author" / "(Author)" role marker from one credit. Public: shared with the app module. */
fun withoutAuthorSuffix(credit: String): String = authorSuffix.replace(MetadataText.line(credit, MetadataText.MAX_AUTHOR), "")
