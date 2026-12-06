package app.mybooks.sources.audiobookshelf

import app.mybooks.data.Book
import app.mybooks.downloads.DownloadCoordinator
import app.mybooks.downloads.HttpFileInput
import app.mybooks.downloads.TransferKind

suspend fun AudiobookshelfRepository.download(book: Book, transfers: DownloadCoordinator): String {
    mapping(book.id)
    check(client().me().canDownload) { "This account cannot download server audio." }
    val job = transfers.enqueue(book.title, "audiobookshelf:${book.id}", TransferKind.HTTP_SET)
    rememberDownload(book.id, job)
    return job
}

suspend fun resolveAudiobookshelfFiles(repository: AudiobookshelfRepository, bookId: String): List<HttpFileInput> = repository.mediaFiles(bookId)

/** Cross-file chapters become adjacent segments with one title and file-relative boundaries. */
fun audiobookshelfChapters(item: AudiobookshelfItem): List<app.mybooks.playback.AudioChapter> {
    val tracks = item.tracks.sortedBy { it.index }
    return item.chapters.sortedBy { it.startSeconds }.flatMap { chapter ->
        if (!chapter.startSeconds.isFinite() || !chapter.endSeconds.isFinite() || chapter.startSeconds < 0 || chapter.endSeconds <= chapter.startSeconds) return@flatMap emptyList()
        tracks.mapIndexedNotNull { index, track ->
            val start = maxOf(chapter.startSeconds, track.startOffsetSeconds)
            val end = minOf(chapter.endSeconds, track.startOffsetSeconds + track.durationSeconds)
            if (end <= start || track.durationSeconds <= 0) null
            else app.mybooks.playback.AudioChapter(chapter.title.take(200), index,
                ((start - track.startOffsetSeconds) * 1000).toLong(), ((end - track.startOffsetSeconds) * 1000).toLong())
        }
    }
}
suspend fun AudiobookshelfRepository.chapters(bookId: String): List<app.mybooks.playback.AudioChapter> = audiobookshelfChapters(remoteItem(bookId))
