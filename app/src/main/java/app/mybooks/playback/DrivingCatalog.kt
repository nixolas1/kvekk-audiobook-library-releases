package app.mybooks.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaConstants
import app.mybooks.BuildConfig
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import java.net.URI
import java.util.Locale

/** A read-only snapshot. Acquisition and protected-audio renewal remain phone actions. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class DrivingCatalog(
    books: List<Book>,
    canReadTrack: (AudioTrack) -> Boolean = { true },
) {
    private val eligible = books.filter { drivingBookEligible(it) && it.tracks.all(canReadTrack) }
        .distinctBy { it.id }
    private val library = eligible.sortedWith(compareBy<Book> { it.title.lowercase(Locale.ROOT) }.thenBy { it.id })
    private val continuing = eligible.filter { !it.finished && it.lastPlayedAt > 0 }
        .sortedWith(compareByDescending<Book> { it.lastPlayedAt }.thenBy { it.id })
    private val recent = eligible.sortedWith(compareByDescending<Book> { it.addedAt }.thenBy { it.id }).take(20)
    private val continueShelf = continuing.take(8).ifEmpty {
        eligible.filter { !it.finished && it.lastPlayedAt == 0L && it.trackIndex == 0 && it.positionMs == 0L }
            .sortedWith(compareByDescending<Book> { it.addedAt }.thenBy { it.id }).take(3)
    }

    fun rootItem(): MediaItem = folder(ROOT_ID, "Kvekk")

    fun item(mediaId: String): MediaItem? = when (mediaId) {
        ROOT_ID -> rootItem()
        CONTINUE_ID -> folder(CONTINUE_ID, if (continuing.isEmpty()) "Start listening" else "Continue listening")
        RECENT_ID -> folder(RECENT_ID, "Recent")
        LIBRARY_ID -> folder(LIBRARY_ID, "Downloaded library")
        else -> playableBook(mediaId)?.let(::bookItem)
    }

    /** Null distinguishes an unknown parent from a known empty shelf. */
    fun children(parentId: String, page: Int, pageSize: Int): List<MediaItem>? = when (parentId) {
        ROOT_ID -> drivingPage(listOf(item(CONTINUE_ID)!!, item(RECENT_ID)!!, item(LIBRARY_ID)!!), page, pageSize)
        CONTINUE_ID -> drivingPage(continueShelf, page, pageSize).map { book ->
            val item = bookItem(book)
            item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon()
                .setSubtitle(drivingContinueSubtitle(book)).build()).build()
        }
        RECENT_ID -> drivingPage(recent, page, pageSize).map(::bookItem)
        LIBRARY_ID -> drivingPage(library, page, pageSize).map(::bookItem)
        else -> null
    }

    fun search(query: String, page: Int, pageSize: Int): List<MediaItem> =
        drivingPage(drivingSearch(library, query), page, pageSize).map(::bookItem)

    fun playableBook(mediaId: String): Book? = eligible.firstOrNull { mediaId(it.id) == mediaId }

    fun resumeBook(): Book? = continuing.firstOrNull()

    fun isEmpty(): Boolean = eligible.isEmpty()

    private fun folder(id: String, title: String): MediaItem = MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false)
            .setArtworkUri(resourceArt(when (id) {
                CONTINUE_ID -> "ic_driving_continue"
                RECENT_ID -> "ic_driving_recent"
                else -> "ic_driving_library"
            }))
            .setExtras(Bundle().apply {
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                    if (id == CONTINUE_ID) MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM else MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
            })
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS).build()).build()

    private fun bookItem(book: Book): MediaItem = MediaItem.Builder().setMediaId(mediaId(book.id))
        .setMediaMetadata(MediaMetadata.Builder().setTitle(book.title).setArtist(book.author)
            .setWriter(book.author).setAlbumTitle(book.title).setIsBrowsable(false).setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
            .setArtworkUri(DrivingArtworkProvider.contentUri(book.id))
            .setExtras(Bundle().apply {
                putInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS, drivingCompletionStatus(book))
                drivingCompletionFraction(book)?.let { putDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE, it) }
                putLong(MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS, MediaConstants.EXTRAS_VALUE_STATUS_DOWNLOADED)
            })
            .build()).build()

    private fun resourceArt(name: String): Uri = Uri.parse("android.resource://${BuildConfig.APPLICATION_ID}/drawable/$name")

    companion object {
        const val ROOT_ID = "driving:root"
        const val CONTINUE_ID = "driving:continue"
        const val RECENT_ID = "driving:recent"
        const val LIBRARY_ID = "driving:library"
        fun mediaId(bookId: String): String = "driving:book:$bookId"
    }
}

/** Every chapter must work locally; a partly downloaded book is not an offline book. */
internal fun drivingBookEligible(book: Book): Boolean = !blocksManagedLibbyPlayback(book) && book.tracks.isNotEmpty() && book.tracks.all { track ->
    !track.offlinePackage && (track.uri.startsWith('/') || runCatching {
        val uri = URI(track.uri)
        when (uri.scheme?.lowercase(Locale.ROOT)) {
            "content" -> !uri.authority.isNullOrBlank()
            "file" -> !uri.path.isNullOrBlank() && uri.path.startsWith('/') && uri.authority.isNullOrEmpty()
            null -> track.uri.startsWith('/')
            else -> false
        }
    }.getOrDefault(false))
}

internal fun drivingSearch(books: List<Book>, query: String): List<Book> {
    val normalized = query.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
    val words = normalized.split(' ').filter(String::isNotBlank)
    if (words.isEmpty()) return emptyList()
    return books.filter { book ->
        val text = listOfNotNull(book.title, book.author, book.series).joinToString(" ").lowercase(Locale.ROOT)
        words.all(text::contains)
    }.sortedWith(compareBy<Book> { it.title.lowercase(Locale.ROOT) != normalized }
        .thenBy { it.finished || it.lastPlayedAt == 0L }
        .thenByDescending { if (!it.finished) it.lastPlayedAt else 0L })
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun drivingCompletionStatus(book: Book): Int = when {
    book.finished -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED
    book.lastPlayedAt > 0 || book.trackIndex > 0 || book.positionMs > 0 -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED
    else -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_NOT_PLAYED
}

/** Unknown chapter lengths must not produce a guessed whole-book progress percentage. */
internal fun drivingCompletionFraction(book: Book): Double? {
    if (book.finished) return 1.0
    if (book.trackIndex !in book.tracks.indices) return null
    val durations = book.tracks.map { it.durationMs }.let { stored ->
        if (stored.size == 1 && stored.single() <= 0 && book.durationMs > 0) listOf(book.durationMs) else stored
    }
    if (durations.any { it <= 0 }) return null
    val total = durations.sumOf { it.toDouble() }
    val index = book.trackIndex
    val played = durations.take(index).sumOf { it.toDouble() } +
        book.positionMs.coerceIn(0, durations[index]).toDouble()
    return (played / total).coerceIn(0.0, 1.0)
}

/** Continue rows use durable whole-book progress, including completed files before the current one. */
internal fun drivingContinueSubtitle(book: Book): String {
    val author = book.author.trim().takeIf { it.isNotBlank() && !it.equals("Unknown author", ignoreCase = true) }
    if (book.finished || book.lastPlayedAt <= 0) return book.author
    val percent = drivingCompletionFraction(book)?.let { (it * 100).toInt().coerceIn(0, 100) }
        ?: return author.orEmpty()
    return if (author != null) "$author · $percent% listened" else "$percent% listened"
}

internal fun <T> drivingPage(items: List<T>, page: Int, pageSize: Int): List<T> {
    if (page < 0 || pageSize <= 0) return emptyList()
    val from = page.toLong() * pageSize.toLong()
    if (from >= items.size) return emptyList()
    return items.subList(from.toInt(), (from + pageSize).coerceAtMost(items.size.toLong()).toInt())
}
