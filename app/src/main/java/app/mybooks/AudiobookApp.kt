package app.mybooks

import android.app.Application
import android.net.Uri
import app.mybooks.data.LibraryRepository
import app.mybooks.data.AudioTrack
import app.mybooks.data.FrogReward
import app.mybooks.data.FrogRewards
import app.mybooks.data.Preferences
import app.mybooks.downloads.DownloadCoordinator
import app.mybooks.downloads.HttpFileInput
import app.mybooks.downloads.ProtectedAudioInput
import app.mybooks.playback.SleepController
import app.mybooks.playback.SoundControls
import app.mybooks.sources.AcquisitionPlan
import app.mybooks.sources.SourceRegistry
import app.mybooks.sources.TransferItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AudiobookApp : CompanionApplication(), coil.ImageLoaderFactory {
    override fun newImageLoader(): coil.ImageLoader = coil.ImageLoader.Builder(this).components {
        add(app.mybooks.sources.AudiobookDbCoverMapper())
        nativeSourceUi.values.forEach { it.artwork(this) }
    }.build()

    val library by lazy { LibraryRepository(this) }
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        DistributionChannel.initializeUpdater(this)
        welcome // Snapshot install state before any library/source bootstrap writes.
        app.mybooks.data.ListeningActivityRepository.get(this) // Establish the local tracking boundary on first launch.
        // Older installs have tracks without measured duration/size; fill them in without blocking the UI.
        background.launch { runCatching { library.enrichMissingMetadata() } }
        background.launch {
            // Credit existing installations without loading a listener's books or bookmark notes.
            runCatching {
                val rewards = FrogRewards(this@AudiobookApp)
                if (FrogReward.FIRST_LIST !in rewards.earned && library.dao.hasCustomList()) rewards.earn(FrogReward.FIRST_LIST)
                if (FrogReward.FIRST_BOOKMARK !in rewards.earned && library.dao.hasBookmark()) rewards.earn(FrogReward.FIRST_BOOKMARK)
            }
        }
        weeklyBackup.ensureScheduled()
        nativeSources.start(background)
        background.launch { libby.cards.collect { cards -> if (cards.isNotEmpty()) sources.syncConnectedLibbyLibraries(cards) } }
        // App leaving the foreground is the last reliable moment to persist coalesced Audiobookshelf progress.
        registerComponentCallbacks(object : android.content.ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) background.launch { runCatching { audiobookshelf.flushProgress() } }
            }
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {}
            @Deprecated("Required by ComponentCallbacks") override fun onLowMemory() {}
        })
    }
    internal val welcome by lazy { app.mybooks.data.WelcomePreferences(this) }
    val seriesPicks by lazy { app.mybooks.data.SeriesPicksRepository(this) }
    val weeklyBackup by lazy { app.mybooks.data.WeeklyBackupManager(this) }
    val preferences by lazy { Preferences(this) }
    val sourceOrder by lazy { app.mybooks.data.SourceOrderPreferences(this) }
    val audiobookshelf by lazy { app.mybooks.sources.audiobookshelf.AudiobookshelfRepository(this, library) }
    private data class NativeBinding(val integration: app.mybooks.sources.NativeSourceIntegration, val ui: app.mybooks.ui.sources.NativeSourceUi? = null) {
        init { require(ui == null || integration.sourceId == ui.sourceId) { "Native source UI registration does not match its provider" } }
    }
    // A future compiled native provider registers here; manifest packages keep the existing restricted runtime.
    val koboLibrary by lazy { app.mybooks.sources.kobo.KoboLibraryRepository(this, library, preferences = preferences, coordinator = { transfers }) }
    val kobo by lazy { app.mybooks.sources.kobo.KoboSource(ownedLibrary = { koboLibrary.ownedBooks() }) }
    val libroLibrary by lazy { app.mybooks.sources.libro.LibroLibraryRepository(this, library, preferences = preferences, coordinator = { transfers }) }
    val libro by lazy { app.mybooks.sources.libro.LibroSource(ownedLibrary = { libroLibrary.ownedBooks() }) }
    val purchaseOffers: app.mybooks.sources.purchase.PurchaseOfferResolver by lazy { app.mybooks.sources.purchase.PurchaseOfferResolver(
        java.io.File(cacheDir, "purchase-offers"), { query -> sources.search(query, "goodreads") }) }
    val downpour: app.mybooks.sources.downpour.DownpourDownloads by lazy { app.mybooks.sources.downpour.DownpourDownloads(library, jobs = { transfers.jobs.value }) }
    internal val hoopla by lazy { app.mybooks.sources.hoopla.hooplaComponents(this, library) { transfers } }
    internal val soulseek by lazy {
        app.mybooks.sources.soulseek.soulseekComponents(this, library) { title, locator ->
            transfers.enqueue(title, locator, app.mybooks.downloads.TransferKind.SOULSEEK, app.mybooks.sources.soulseek.SoulseekSource.ID)
        }
    }
    private val nativeBindings: List<NativeBinding> by lazy { listOf(NativeBinding(
        app.mybooks.sources.audiobookshelf.audiobookshelfIntegration(audiobookshelf),
        app.mybooks.sources.audiobookshelf.AudiobookshelfNativeUi(audiobookshelf)),
        NativeBinding(app.mybooks.sources.libro.libroIntegration(libro, libroLibrary), app.mybooks.sources.libro.LibroNativeUi(this, libroLibrary)),
        NativeBinding(app.mybooks.sources.downpour.downpourIntegration(downpour), app.mybooks.sources.downpour.DownpourNativeUi(this, downpour)),
        NativeBinding(app.mybooks.sources.kobo.koboIntegration(kobo, koboLibrary), app.mybooks.ui.sources.KoboNativeUi(kobo, repository = koboLibrary) { book ->
            library.add(app.mybooks.data.Book(title = book.title, author = book.author, description = book.description, coverUrl = book.coverUrl,
                sourceId = book.sourceId, sourceBookId = book.id, narrator = book.narrator, durationMs = book.durationMs, releaseDate = book.releaseDate))
        }),
        NativeBinding(hoopla.integration, app.mybooks.sources.hoopla.HooplaNativeUi(this, hoopla.repository, hoopla.account)),
        NativeBinding(soulseek.integration, app.mybooks.sources.soulseek.SoulseekNativeUi(this, soulseek.repository, soulseek.account))) }
    val nativeSources by lazy { app.mybooks.sources.NativeSourceRegistry(nativeBindings.map { it.integration }) }
    internal val nativeSourceUi by lazy { nativeBindings.mapNotNull { binding -> binding.ui?.let { binding.integration.sourceId to it } }.toMap() }
    val libby by lazy { app.mybooks.sources.libby.LibbyClient(this) }
    val sources by lazy { SourceRegistry(this, nativeSources) }
    val libraryThing by lazy { app.mybooks.sources.librarything.LibraryThingConnection.create(this) }
    val discovery by lazy {
        val metadata = app.mybooks.sources.DiscoveryMetadata(app.mybooks.sources.OkHttpFetcher())
        app.mybooks.data.DiscoveryRepository(library.dao,
            search = { target -> when (target.kind) {
                "releases" -> app.mybooks.sources.CatalogSearchBatch(if (sources.discoveryEnabled("audible")) sources.audible.newAudioByAuthor(target.name) else emptyList(), emptyMap(), 0)
                "topic" -> sources.browseAll(target.name)
                else -> sources.searchAll(target.name)
            } },
            metadata = { target -> if (sources.discoveryEnabled("audiobookdb")) metadata.books(target.kind, target.name) else emptyList() },
            recordingDetail = sources::detail,
            canRemoveRatingRecord = { book ->
                transfers.jobs.value.isEmpty() && app.mybooks.playback.ListeningHistory.get(this).events.value.none { it.bookId == book.id }
            },
            readRecovery = library.readRecovery,
            cacheScope = { "libby:${sources.libbyLibraries.value.joinToString(",") { it.key }}:${sources.audible.signedInMarket()?.id ?: "us"}:${sources.discoveryScope()}" })
    }
    val torBox by lazy { app.mybooks.downloads.torbox.TorBoxClient(app.mybooks.sources.auth.AndroidSecretStore(this)) }
    val sleep by lazy { SleepController(this, preferences) }
    val sound by lazy { SoundControls(this) }
    val cast by lazy { app.mybooks.playback.CastSupport(this) }
    val audibleOffline by lazy {
        app.mybooks.downloads.audible.AudibleOfflineEngine(this,
            resolve = sources.audible::requestWidevineDownload,
            requestLicense = { asin, challenge, scope -> sources.audible.requestWidevineLicense(asin, challenge, scope) },
            currentAccountScope = sources.audible::widevineAccountScope,
            enabled = { !DistributionChannel.allowsAudibleDecrypt || app.mybooks.downloads.audible.NativeAudiblePreference.get(this).enabled },
            allowAacLc = !DistributionChannel.allowsAudibleDecrypt)
    }
    val transfers: DownloadCoordinator by lazy {
        DownloadCoordinator(this, { preferences.destination }, protectedAudioResolver = if (!DistributionChannel.allowsAudibleDecrypt) null else { locator ->
            require(locator.matches(Regex("audible:[A-Z0-9]{10}"))) { "Unsupported audiobook source reference." }
            val download = sources.audible.requestDownload(locator.substringAfter(':'))
            ProtectedAudioInput(download.url, download.keyHex, download.ivHex, download.activationBytes)
        }, libbyClient = libby, libbyDownloadMethod = { preferences.state.value.libbyDownloadMethod }, libbySingleM4b = { preferences.state.value.libbySingleM4b }, uploadRunner = audiobookshelf::runUpload, nativeAudio = audibleOffline, torBoxClient = torBox, httpFilesResolver = { locator ->
            nativeSources.resolveFiles(locator) { reference ->
                // Fresh (possibly signed) URLs on every run; only plain HTTP files are accepted for a file set.
                val ready = sources.resolveReference(reference) as? AcquisitionPlan.Ready ?: error("The source has no files ready.")
                ready.items.mapIndexed { index, item ->
                    val file = item as? TransferItem.HttpFile ?: error("Unsupported item in a file set.")
                    HttpFileInput(file.url, file.displayName.orEmpty(), file.expectedBytes, file.sha256, sequence = index)
                }
            }
        }, nativeOfflineDownload = nativeSources::downloadOffline, nativeOfflineRemove = nativeSources::removeOffline, soulseekEngine = soulseek.downloadEngine) { job, assets ->
            val asset = assets.singleOrNull()
            if (asset?.offlinePackage == true && nativeSources.attachOffline(job.source, asset, job.id)) return@DownloadCoordinator
            if (!nativeSources.attachDownloaded(job.source, assets, job.id)) library.acceptDownload(job.id, job.title, job.source, job.kind.name,
                assets.map { AudioTrack(it.uri, it.name, durationMs = it.durationMs, managed = true, offlinePackage = it.offlinePackage, sizeBytes = it.sizeBytes, chapters = it.chapters) }, sourceId = job.originSourceId)
        }
    }
}
