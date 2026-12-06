package app.mybooks.sources.hoopla

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import app.mybooks.data.Book
import app.mybooks.data.LibraryRepository
import app.mybooks.downloads.DownloadCoordinator
import app.mybooks.downloads.DownloadedAudio
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.NativeCatalogImport
import app.mybooks.sources.NativeOfflineDownloadCapability
import app.mybooks.sources.NativeSourceIntegration

@OptIn(UnstableApi::class)
internal data class HooplaComponents(
    val account: HooplaAccount,
    val source: HooplaSource,
    val repository: HooplaLibraryRepository,
    val playback: HooplaPlayback,
    val offlineEngine: HooplaOfflineEngine,
    val integration: NativeSourceIntegration,
)

@OptIn(UnstableApi::class)
internal fun hooplaComponents(
    context: Context,
    library: LibraryRepository,
    coordinator: (() -> DownloadCoordinator)? = null,
): HooplaComponents {
    val appContext = context.applicationContext
    val client = HooplaClient()
    val metadataStore = HooplaMetadataStore(appContext)
    val account = HooplaAccount.get(appContext)
    val grantStore = HooplaGrantStore()
    val offlineStore = HooplaOfflineStore(appContext)
    var offlineEngineRef: HooplaOfflineEngine? = null
    val repository = HooplaLibraryRepository(
        library = library,
        account = account,
        metadataStore = metadataStore,
        grantStore = grantStore,
        coordinator = coordinator,
        offlineEngineProvider = { offlineEngineRef },
    )
    val offlineEngine = HooplaOfflineEngine(
        context = appContext,
        account = account,
        // Not repository::titleDetail: its no-circulation cleanup takes the engine's title lock,
        // which download() already holds, so a queued title without circulation hangs in Resolving.
        detailFetcher = account::titleDetail,
        store = offlineStore,
    )
    offlineEngineRef = offlineEngine
    val source = HooplaSource(
        client = client,
        authTokenProvider = { account.session()?.token },
        patronIdProvider = { account.session()?.activePatronId },
        borrowedOverlay = { repository.borrowedOverlayMap() },
    )
    val playback = HooplaPlayback(
        account = account,
        repository = repository,
        client = client,
        grantStore = grantStore,
        offlineEngine = offlineEngine,
    )
    val integration = hooplaIntegration(
        source = source,
        repository = repository,
        playback = playback,
    )
    return HooplaComponents(
        account = account,
        source = source,
        repository = repository,
        playback = playback,
        offlineEngine = offlineEngine,
        integration = integration,
    )
}

@OptIn(UnstableApi::class)
internal fun hooplaIntegration(
    source: HooplaSource = HooplaSource(),
    repository: HooplaLibraryRepository? = null,
    playback: HooplaPlayback? = null,
) = NativeSourceIntegration(
    sourceId = HooplaSource.ID,
    catalog = source,
    catalogImport = repository?.let { repo ->
        object : NativeCatalogImport {
            override suspend fun importCatalog(book: CatalogBook) = repo.importCatalog(book)
        }
    },
    offlineDownloads = repository?.let { repo ->
        object : NativeOfflineDownloadCapability {
            override suspend fun enqueue(book: Book, transfers: DownloadCoordinator): String =
                repo.enqueueOffline(book, transfers)

            override suspend fun download(
                jobId: String,
                payload: String,
                title: String,
                onStatus: (String, String?) -> Unit,
                onProgress: (Long, Long) -> Unit,
            ): DownloadedAudio = repo.downloadOffline(jobId, payload, title, onStatus, onProgress)

            override suspend fun attachDownloaded(payload: String, asset: DownloadedAudio, jobId: String) =
                repo.attachOffline(payload, asset, jobId)

            override suspend fun removeOffline(idOrUri: String) =
                repo.removeOffline(idOrUri)

            override fun ownsOfflinePackage(idOrUri: String): Boolean =
                repo.ownsOfflinePackage(idOrUri)
        }
    },
    playback = playback,
    drmPlayback = playback,
)
