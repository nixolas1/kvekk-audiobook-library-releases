package app.mybooks.sources.libro

import app.mybooks.data.Book
import app.mybooks.downloads.*
import app.mybooks.sources.*

fun libroIntegration(source: LibroSource = LibroSource(), repository: LibroLibraryRepository? = null) = NativeSourceIntegration(
    sourceId = LibroSource.ID, catalog = source,
    catalogImport = repository?.let { repo -> object : NativeCatalogImport { override suspend fun importCatalog(book: CatalogBook) = repo.importCatalog(book) } },
    downloads = repository?.let { repo -> object : NativeDownloadCapability {
        override suspend fun enqueue(book: Book, transfers: DownloadCoordinator) = repo.enqueue(book, transfers)
        override suspend fun resolveFiles(payload: String) = repo.resolveFiles(payload)
        override suspend fun attachDownloaded(payload: String, assets: List<DownloadedAudio>) { error("A transfer identity is required to attach Libro.fm audio.") }
        override suspend fun attachDownloaded(payload: String, assets: List<DownloadedAudio>, jobId: String) = repo.attachDownloaded(payload, assets, jobId)
    } },
)
