package app.mybooks.sources.soulseek

import android.content.Context
import app.mybooks.data.Book
import app.mybooks.data.LibraryRepository
import app.mybooks.downloads.DownloadCoordinator
import app.mybooks.downloads.DownloadedAudio
import app.mybooks.downloads.HttpFileInput
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.NativeCatalogImport
import app.mybooks.sources.NativeDownloadCapability
import app.mybooks.sources.NativeSourceIntegration
import java.io.File

data class SoulseekComponents(
    val account: SoulseekAccount,
    val client: SoulseekClient,
    val offerStore: SoulseekOfferStore,
    val source: SoulseekSource,
    val downloadEngine: SoulseekDownloadEngine,
    val repository: SoulseekLibraryRepository,
    val integration: NativeSourceIntegration,
)

fun soulseekComponents(
    context: Context,
    library: LibraryRepository,
    enqueueTransfer: (title: String, locator: String) -> String,
): SoulseekComponents {
    val appContext = context.applicationContext
    val account = SoulseekAccount.get(appContext)
    val client = SoulseekClient()
    val offerStore = SoulseekOfferStore(File(appContext.filesDir, "soulseek"))
    val source = SoulseekSource(
        credentialsProvider = account::credentials,
        client = client,
        offerStore = offerStore,
    )
    val downloadEngine = SoulseekDownloadRunner(
        account = account,
        client = client,
        offerStore = offerStore,
    )
    val repository = SoulseekLibraryRepository(
        library = library,
        account = account,
        client = client,
        offerStore = offerStore,
        enqueueTransfer = enqueueTransfer,
    )
    val integration = soulseekIntegration(source = source, repository = repository)
    return SoulseekComponents(
        account = account,
        client = client,
        offerStore = offerStore,
        source = source,
        downloadEngine = downloadEngine,
        repository = repository,
        integration = integration,
    )
}

fun soulseekIntegration(
    source: SoulseekSource,
    repository: SoulseekLibraryRepository? = null,
): NativeSourceIntegration = NativeSourceIntegration(
    sourceId = SoulseekSource.ID,
    catalog = source,
    catalogImport = repository?.let { repo ->
        object : NativeCatalogImport {
            override suspend fun importCatalog(book: CatalogBook): Book = repo.importCatalog(book)
        }
    },
    downloads = repository?.let { repo ->
        object : NativeDownloadCapability {
            override suspend fun enqueue(book: Book, transfers: DownloadCoordinator): String =
                repo.enqueueBook(book)

            override suspend fun resolveFiles(payload: String): List<HttpFileInput> {
                error("Soulseek downloads run through SoulseekDownloadEngine rather than HTTP file resolution.")
            }

            override suspend fun attachDownloaded(payload: String, assets: List<DownloadedAudio>) {
                error("A transfer identity is required to attach Soulseek audio.")
            }

            override suspend fun attachDownloaded(
                payload: String,
                assets: List<DownloadedAudio>,
                jobId: String,
            ) {
                repo.attachDownloaded(payload, assets, jobId)
            }
        }
    },
)
