package app.mybooks.playback

import app.mybooks.DistributionChannel
import app.mybooks.data.Book
import app.mybooks.downloads.LibbyReference

/** Keep old exports on disk, but never present managed loan audio as owned playback in Play. */
internal fun blocksManagedLibbyPlayback(book: Book, isPlayDistribution: Boolean = DistributionChannel.isPlayDistribution): Boolean =
    isPlayDistribution && book.tracks.any { it.managed } &&
        (book.acquisitionKind == "LIBBY" || book.acquisitionSourceId == "no.deichman.libby" ||
            book.acquisitionUri?.let(LibbyReference::decode) != null)
