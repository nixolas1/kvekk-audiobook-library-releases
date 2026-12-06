package app.mybooks.sources.downpour

import app.mybooks.data.Book
import app.mybooks.downloads.*
import app.mybooks.sources.*

fun downpourIntegration(repository: DownpourDownloads, source: DownpourSource = DownpourSource()) = NativeSourceIntegration(
    sourceId = DownpourSource.ID, catalog = source,
    catalogImport = object : NativeCatalogImport {
        override suspend fun importCatalog(book: CatalogBook) = repository.importCatalog(book)
    },
    downloads = object : NativeDownloadCapability {
        override suspend fun enqueue(book: Book, transfers: DownloadCoordinator) = repository.enqueue(book, transfers)
        override suspend fun resolveFiles(payload: String) = repository.resolveFiles(payload)
        override suspend fun attachDownloaded(payload: String, assets: List<DownloadedAudio>) { error("A transfer identity is required to attach Downpour audio.") }
        override suspend fun attachDownloaded(payload: String, assets: List<DownloadedAudio>, jobId: String) = repository.attachDownloaded(payload, assets, jobId)
    },
)
