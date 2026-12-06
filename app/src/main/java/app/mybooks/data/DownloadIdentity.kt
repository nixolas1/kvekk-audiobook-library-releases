package app.mybooks.data

import app.mybooks.downloads.UrlRules
import java.util.Locale

/** Tracker changes or choosing TorBox must not discard a saved release's metadata and history. */
internal fun matchingDownloadBook(books: List<Book>, jobId: String, title: String, source: String, kind: String): Book? {
    books.firstOrNull { it.acquisitionId == jobId }?.let { return it }
    books.firstOrNull { it.acquisitionUri == source && it.title == title }?.let { return it }
    if (kind == "AAXC") return books.filter {
        it.title == title && it.acquisitionUri?.let { locator ->
            app.mybooks.sources.audible.AudibleAudioChoice.sameRecording(locator, source)
        } == true
    }.singleOrNull()
    if (kind !in torrentKinds) return null
    val hash = UrlRules.magnetHash(source) ?: return null
    val name = title.downloadTitleKey()
    // A torrent can contain several books: never match its hash alone.
    return books.filter {
        it.acquisitionKind in torrentKinds && it.title.downloadTitleKey() == name &&
            it.acquisitionUri?.let(UrlRules::magnetHash) == hash
    }.singleOrNull()
}

private val torrentKinds = setOf("TORRENT", "TORBOX")
private fun String.downloadTitleKey() = trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)
