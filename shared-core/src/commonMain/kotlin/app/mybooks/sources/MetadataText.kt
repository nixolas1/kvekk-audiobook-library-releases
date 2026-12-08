package app.mybooks.sources

/** Bounds external metadata before matching. Punctuation and credit separators stay unchanged. */
object MetadataText {
    const val MAX_TITLE = 300
    const val MAX_AUTHOR = 300
    const val MAX_SERIES = 200
    const val MAX_TAG = 60
    const val MAX_TAGS = 20

    /** Linear scan with bounded output, without regular expressions or intermediate copies. */
    fun line(raw: String?, max: Int = MAX_TITLE): String {
        require(max >= 0)
        if (raw == null || max == 0) return ""
        val result = StringBuilder(minOf(raw.length, max))
        var space = false
        for (c in raw) {
            if (c.isWhitespace()) {
                space = result.isNotEmpty()
            } else if (!c.isISOControl()) {
                if (space && result.length < max) result.append(' ')
                space = false
                if (result.length == max) break
                result.append(c)
                if (result.length == max) break
            }
        }
        // Never leave half of a UTF-16 surrogate pair at the truncation boundary.
        if (result.isNotEmpty() && result.last().isHighSurrogate()) result.deleteAt(result.lastIndex)
        return result.toString().trimEnd()
    }
}

/** Use at source and persistence boundaries; recording facts and locators are untouched. */
fun CatalogBook.normalizedMetadata(): CatalogBook = copy(
    title = MetadataText.line(title),
    author = MetadataText.line(author, MetadataText.MAX_AUTHOR),
    series = series?.let { MetadataText.line(it, MetadataText.MAX_SERIES) }?.ifEmpty { null },
    narrator = narrator?.let { MetadataText.line(it, MetadataText.MAX_AUTHOR) }?.ifEmpty { null },
    tags = tags.take(MetadataText.MAX_TAGS).map { MetadataText.line(it, MetadataText.MAX_TAG) }
        .filter(String::isNotEmpty).distinct(),
)
