package app.mybooks.ui

import app.mybooks.data.Book
import java.net.URI

/** Only an actually remote selected track gets a streaming label. Downloads have no origin row. */
internal fun playbackOrigin(book: Book, trackIndex: Int, serverName: String? = null): String? {
    val track = book.tracks.getOrNull(trackIndex) ?: return null
    if (track.offlinePackage) return null
    val uri = runCatching { URI(track.uri) }.getOrNull() ?: return null
    val source = when (uri.scheme?.lowercase()) {
        "abs" -> serverName?.takeIf { it.isNotBlank() } ?: "Audiobookshelf"
        "http", "https", "rtsp", "rtmp" -> uri.host?.takeIf { it.isNotBlank() } ?: return null
        else -> return null
    }
    return "Streaming from $source"
}
