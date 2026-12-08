package app.mybooks.data

import app.mybooks.sources.MetadataText

/** Read-time protection also covers rows imported by older app versions. */
internal fun Book.normalizedMetadata(): Book = copy(
    title = MetadataText.line(title),
    author = MetadataText.line(author, MetadataText.MAX_AUTHOR),
    series = series?.let { MetadataText.line(it, MetadataText.MAX_SERIES) }?.ifEmpty { null },
    narrator = narrator?.let { MetadataText.line(it, MetadataText.MAX_AUTHOR) }?.ifEmpty { null },
)
