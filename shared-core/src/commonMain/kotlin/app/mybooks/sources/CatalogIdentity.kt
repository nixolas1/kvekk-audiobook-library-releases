package app.mybooks.sources

private fun identityText(text: String): String = replaceUnicodePattern(
    replaceUnicodePattern(decomposeUnicode(text, compatibility = true), "\\p{M}+", "").lowercase(),
    "[^\\p{L}\\p{N}]", "",
)

private val authorSeparators = Regex("\\s*(?:[;&]|,|\\band\\b)\\s*", RegexOption.IGNORE_CASE)

/**
 * Conservative work matching: same author set (order-insensitive) and same title once known audiobook
 * annotations and a leading article are ignored. Unknown authors and different titles/volumes/bundles
 * never auto-merge: "(Book 2)", "Omnibus" and similar text stays part of the title.
 */
fun catalogWorkKey(book: CatalogBook): String {
    val title = identityText(SearchRanking.withoutLeadingArticle(SearchRanking.normalize(SearchRanking.stripAnnotations(book.title))))
    val authors = MetadataText.line(book.author, MetadataText.MAX_AUTHOR).split(authorSeparators).map(::identityText).filter { it.isNotEmpty() }.distinct().sorted()
    if (title.isBlank() || authors.isEmpty() || authors == listOf("unknownauthor")) return "source:${book.sourceId}:${book.id}"
    return "work:$title|${authors.joinToString(",")}"
}
