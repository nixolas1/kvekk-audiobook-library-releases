package app.mybooks.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.mybooks.data.Book

/** The one place a library track becomes a playable item ("bookId/index"); in-app and external controllers share it. */
internal fun libraryMediaItem(book: Book, index: Int, extras: Bundle = Bundle()): MediaItem {
    val track = book.tracks[index]
    if (track.uri.startsWith("audible-offline:") || AudibleEncryptedPlayback.owns(track.uri)) {
        extras.putString(ProtectedOfflinePlayback.ORIGINAL_URI, track.uri)
    }
    return MediaItem.Builder().setMediaId("${book.id}/$index").setUri(track.uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(book.title).setArtist(book.author).setSubtitle(track.name)
            .setExtras(extras).setArtworkUri(book.coverUrl?.let(Uri::parse)).build()).build()
}
