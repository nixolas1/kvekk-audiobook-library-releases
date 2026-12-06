package app.mybooks.sources.kobo

import app.mybooks.data.Book
import app.mybooks.downloads.*
import app.mybooks.sources.*

/** Account-owned recordings resolve fresh delivery links each time the core queue runs or retries. */
fun koboIntegration(source: KoboSource = KoboSource(), repository: KoboLibraryRepository? = null) = NativeSourceIntegration(
    sourceId = KoboSource.ID, catalog = source,
    catalogImport = repository?.let { repo -> object : NativeCatalogImport {
        override suspend fun importCatalog(book: CatalogBook) = repo.importCatalog(book)
    } },
    downloads = repository?.let { repo -> object : NativeDownloadCapability {
        override suspend fun enqueue(book: Book, transfers: DownloadCoordinator) = repo.enqueue(book, transfers)
        override suspend fun resolveFiles(payload: String) = repo.resolveFiles(payload)
        override suspend fun attachDownloaded(payload: String, assets: List<DownloadedAudio>) { error("A transfer identity is required to attach Kobo audio.") }
        override suspend fun attachDownloaded(payload: String, assets: List<DownloadedAudio>, jobId: String) = repo.attachDownloaded(payload, assets, jobId)
    } },
)
