package app.mybooks.sources.audiobookshelf

import androidx.media3.datasource.DataSource
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.downloads.*
import app.mybooks.playback.AudiobookshelfDataSource
import app.mybooks.playback.AudioChapter
import app.mybooks.sources.*

/** One provider registration; protocol, recording identity and account policy stay here. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun audiobookshelfIntegration(repository: AudiobookshelfRepository) = NativeSourceIntegration(
    sourceId = AudiobookshelfRepository.SOURCE_ID,
    catalog = AudiobookshelfSource { repository },
    catalogImport = object : NativeCatalogImport {
        override suspend fun importCatalog(book: CatalogBook) = repository.importCatalog(book)
    },
    downloads = object : NativeDownloadCapability {
        override suspend fun enqueue(book: Book, transfers: DownloadCoordinator) = repository.download(book, transfers)
        override suspend fun resolveFiles(payload: String) = resolveAudiobookshelfFiles(repository, payload)
        override suspend fun attachDownloaded(payload: String, assets: List<DownloadedAudio>) {
            repository.acceptDownloaded(payload, assets.map { AudioTrack(it.uri, it.name, durationMs = it.durationMs, managed = true, sizeBytes = it.sizeBytes) })
        }
    },
    playback = object : NativePlaybackCapability {
        override suspend fun prepare(book: Book) = repository.preparePlayback(book)
        override suspend fun chapters(book: Book): List<AudioChapter> = repository.chapters(book.id)
        override suspend fun record(event: NativePlaybackEvent) {
            repository.recordProgress(event.bookId, event.track, event.position, event.finished, event.intent,
                event.listenedMs, event.eventAt, event.startTrack, event.startPosition, event.startedAt)
        }
    },
    lifecycle = NativeSourceLifecycle(repository::startBackgroundSync),
    playbackDataSources = mapOf("abs" to DataSource.Factory { AudiobookshelfDataSource(repository) }),
)
