package app.mybooks.ui

import app.mybooks.sources.CatalogBook

/** Only explicit facts in this release's own text; never infer encoding from another recording. */
internal fun reportedQuality(offer: CatalogBook): String? {
    val format = Regex("Format:\\s*([A-Za-z0-9.+-]+)", RegexOption.IGNORE_CASE).find(offer.description)?.groupValues?.get(1)
    val bitrate = Regex("Bitrate:\\s*(\\d+(?:\\.\\d+)?\\s*[kK](?:bps|b/s))", RegexOption.IGNORE_CASE).find(offer.description)?.groupValues?.get(1)
    return listOfNotNull(format, bitrate).joinToString(" · ").takeIf { it.isNotBlank() }
}
