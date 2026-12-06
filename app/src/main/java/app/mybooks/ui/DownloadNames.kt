package app.mybooks.ui

import app.mybooks.downloads.FileNames
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Use a magnet display name or audio filename; never turn a signed query into a book title. */
internal fun suggestedDownloadTitle(source: String): String {
    val raw = source.trim()
    val name = if (raw.startsWith("magnet:?", ignoreCase = true)) {
        ("https://magnet.invalid/?" + raw.substring(8)).toHttpUrlOrNull()?.queryParameter("dn")
    } else {
        raw.toHttpUrlOrNull()?.pathSegments?.lastOrNull()?.takeIf(FileNames::isAudioName)
            ?.substringBeforeLast('.')
    }
    return name?.filterNot(Char::isISOControl)?.trim()?.take(200)?.takeIf(String::isNotBlank) ?: "Audiobook"
}


/** Keep a specific queued title when the library still holds the shorter catalog title. */
internal fun downloadDisplayTitle(queued: String, saved: String?): String {
    val title = saved?.trim()?.takeIf(String::isNotEmpty) ?: return queued
    return if (queued.startsWith("$title:", ignoreCase = true)) queued else title
}

/** Catalog estimates and transfer bytes can describe a different encoding than the saved audio. */
internal fun downloadedSizeBytes(book: app.mybooks.data.Book): Long =
    book.tracks.takeIf { it.isNotEmpty() && it.all { track -> track.sizeBytes > 0 } }
        ?.sumOf { it.sizeBytes } ?: 0
