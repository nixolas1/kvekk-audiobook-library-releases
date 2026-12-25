@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.mybooks.ui

import app.mybooks.DistributionChannel
import app.mybooks.updates.LocalUpdateScreenUncovered
import app.mybooks.updates.ProfileUpdateNotice
import app.mybooks.downloads.LibbyDownloadMethod
import app.mybooks.downloads.LibbyReference
import app.mybooks.sources.libby.LibbyLoan

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.animation.*
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.AudiobookApp
import app.mybooks.ui.sources.NativeSourceUi
import app.mybooks.data.*
import app.mybooks.downloads.*
import app.mybooks.playback.*
import app.mybooks.sources.*
import app.mybooks.sources.audible.AudibleLoginRequest
import app.mybooks.sources.NativePlaybackEvent
import app.mybooks.sources.audible.AudibleAudioChoice
import app.mybooks.sources.audible.AudibleSource
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import app.mybooks.R
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.flow.first

private data class PendingBookDownload(val title: String, val reference: String, val kind: TransferKind, val sourceId: String? = null)

internal val Paper @Composable get() = MaterialTheme.colorScheme.background
internal val Muted @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val Blue @Composable get() = MaterialTheme.colorScheme.primary
internal val Ink @Composable get() = MaterialTheme.colorScheme.onSurface

@Composable
fun MyAudiobooks(app: AudiobookApp, playback: PlaybackConnection, installUrl: String? = null, onInstallUrlConsumed: () -> Unit = {}, releaseKey: String? = null, onReleaseConsumed: () -> Unit = {}) {
    val settings by app.preferences.state.collectAsStateWithLifecycle()
    NighttimeAppTheme(settings) {
      BookPreviewHost(playback) {
      AudiobookshelfUploadHost(app.audiobookshelf) {
      Box(Modifier.fillMaxSize()) {
        val colors = MaterialTheme.colorScheme
        val books by app.library.books.collectAsStateWithLifecycle(emptyList())
        val cloudState by app.audiobookshelf.state.collectAsStateWithLifecycle()
        val loadedLibraryLists by app.library.lists.collectAsStateWithLifecycle(initialValue = null)
        val libraryLists = loadedLibraryLists.orEmpty()
        val libraryMemberships by app.library.listMemberships.collectAsStateWithLifecycle(emptyList())
        var selectedListId by rememberSaveable { mutableStateOf<String?>(null) }
        var listSelectorOpen by remember { mutableStateOf(false) }
        var listsBook by remember { mutableStateOf<Book?>(null) }
        LaunchedEffect(loadedLibraryLists) { if (loadedLibraryLists != null && selectedListId != null && selectedListId != "default" && libraryLists.none { it.id == selectedListId }) selectedListId = null }
        val follows by app.library.follows.collectAsStateWithLifecycle(emptyList())
        val taste by app.discovery.feedback.collectAsStateWithLifecycle(emptyList())
        val player by playback.stable.collectAsStateWithLifecycle()
        val position = playback.position.collectAsStateWithLifecycle()
        val restoredBook by playback.restoredBookId.collectAsStateWithLifecycle()
        val startupReady by playback.startupRestorationComplete.collectAsStateWithLifecycle()
        val playerBook = remember(books, player.bookId) { books.firstOrNull { it.id == player.bookId } }
        // Jobs republish every 400 ms while downloading; the app root only needs the active count.
        val activeTransferCount by app.transfers.activeCount.collectAsStateWithLifecycle()
        val libbyMetadataRevision by app.libby.loanMetadataRevision.collectAsStateWithLifecycle()
        val libbyLendingDiagnostic by app.libby.lendingDiagnostic.collectAsStateWithLifecycle()
        val libbyRecoveryUrls = remember(books, libbyMetadataRevision) {
            books.filter { it.sourceId == "no.deichman.libby" && it.acquisitionUri != null }.groupBy { it.acquisitionUri!! }
                .mapNotNull { (reference, matches) ->
                    val ids = LibbyReference.decode(reference)
                    val key = ids?.let { app.libby.loanMetadata(it.first, it.second)?.libraryKey }
                    libbyDownloadRecoveryUrl(reference, matches, key)?.let { reference to it }
                }.toMap()
        }
        val installedSources by app.sources.sources.collectAsStateWithLifecycle()
        val sourceOrder by app.sourceOrder.state.collectAsStateWithLifecycle()
        val sources = remember(installedSources, sourceOrder) { orderSources(installedSources, sourceOrder) { it.id } }
        val discoverySelection by app.sources.discoverySelection.collectAsStateWithLifecycle()
        val discoverySources = remember(sources, discoverySelection) { sources.filter { app.sources.discoveryEnabled(it.id) } }
        val welcome by app.welcome.state.collectAsStateWithLifecycle()
        var replayWelcome by rememberSaveable { mutableStateOf(false) }
        val libbyLibraries by app.sources.libbyLibraries.collectAsStateWithLifecycle()
        val libbyLibrary by app.sources.libbyLibrary.collectAsStateWithLifecycle()
        val libbyCards by app.libby.cards.collectAsStateWithLifecycle()
        val accounts by app.sources.accounts.collectAsStateWithLifecycle()
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val snackbar = remember { SnackbarHostState() }
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var libraryDownloads by rememberSaveable { mutableStateOf(false) }
        var libraryFilter by rememberSaveable { mutableStateOf("All") }
        var libraryQuery by rememberSaveable { mutableStateOf("") }
        var librarySearchOpen by rememberSaveable { mutableStateOf(false) }
        var profilePage by rememberSaveable { mutableStateOf("Profile") }
        var libraryRoot by rememberSaveable { mutableIntStateOf(0) }
        var discoveryRoot by rememberSaveable { mutableIntStateOf(0) }
        var profileRoot by rememberSaveable { mutableIntStateOf(0) }
        var torrentChoice by remember { mutableStateOf<PendingBookDownload?>(null) }
        var afterTorBox by remember { mutableStateOf<PendingBookDownload?>(null) }
        var afterAudible by remember { mutableStateOf<CatalogBook?>(null) }
        var passwordSource by remember { mutableStateOf<SourceInfo?>(null) }
        var termsSource by remember { mutableStateOf<String?>(null) }
        var libbyConnected by remember { mutableStateOf(app.libby.connected) }
        var libbyLoansOpen by rememberSaveable { mutableStateOf(false) }
        var libbyRequested by rememberSaveable(stateSaver = androidx.compose.runtime.saveable.listSaver<CatalogBook?, String>(
            save = { it?.let { book -> listOf(book.sourceId, book.id, book.title, book.author, book.coverUrl.orEmpty()) } ?: emptyList() },
            restore = { if (it.size == 5) CatalogBook(it[0], it[1], it[2], it[3], coverUrl = it[4].ifBlank { null }) else null }
        )) { mutableStateOf<CatalogBook?>(null) }
        var libbyLibraryOpen by rememberSaveable { mutableStateOf(false) }
        var publicLibrarySource by rememberSaveable { mutableStateOf<String?>(null) }
        var marketplaceOpen by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(installUrl) { if (installUrl != null) marketplaceOpen = true }
        val pageState = rememberSaveableStateHolder()
        val pageKey = "$tab:${when (tab) { 0 -> libraryRoot; 1 -> discoveryRoot; else -> profileRoot }}"
        val exploreSearchSession = rememberExploreSearchSession()
        val discoveryState = remember(discoverySources, libbyLibraries.joinToString(",") { it.key }, app.sources.audible.signedInMarket()?.id) { DiscoveryHomeState() }
        // Scope removal must suspend alarms even when Discover is not mounted or no source remains.
        val releaseScopeRepository = remember(app) { ReleaseRepository(app) }
        val releaseHomeState by releaseScopeRepository.state.collectAsStateWithLifecycle()
        val releaseHomeLanguage by remember(app) { LanguagePreferences.get(app) }.filter.collectAsStateWithLifecycle()
        val homeReleaseEntries = remember(releaseHomeState, releaseHomeLanguage) {
            releaseHomeState.entries.filter { it.key !in releaseHomeState.hidden && releaseHomeLanguage.allows(it.book) }
        }
        val releaseRefreshScope = rememberCoroutineScope()
        rememberReleaseCalendar(onRefresh = {
            releaseRefreshScope.launch(Dispatchers.IO) { releaseScopeRepository.reconcile() }
        })
        val releaseScopeMarket = app.sources.audible.signedInMarket()?.id ?: "us"
        LaunchedEffect(discoverySources, releaseScopeMarket, follows) {
            withContext(Dispatchers.IO) {
                releaseScopeRepository.reconcileScope(discoverySources.map { it.id }.toSet(), releaseScopeMarket, follows)
            }
        }
        var torBoxSignIn by remember { mutableStateOf(false) }
        var torBoxConnected by remember { mutableStateOf(app.torBox.isAuthenticated()) }
        var audibleMarketOpen by remember { mutableStateOf(false) }
        var audibleLogin by remember { mutableStateOf<AudibleLoginRequest?>(null) }
        var sourceNotice by remember { mutableStateOf<String?>(null) }
        var playerOpen by rememberSaveable { mutableStateOf(false) }
        var downloadOpen by remember { mutableStateOf(false) }
        var detail by remember { mutableStateOf<Book?>(null) }
        var returnToPlayerFrom by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(detail?.id) {
            if (detail?.id != returnToPlayerFrom) returnToPlayerFrom = null
        }
        var catalogDetail by remember { mutableStateOf<CatalogGroup?>(null) }
        var libbyReturnTab by rememberSaveable { mutableIntStateOf(2) }
        var libbyReturnPage by rememberSaveable { mutableStateOf("Sources") }
        var libbyReturnCatalog by remember { mutableStateOf<CatalogGroup?>(null) }
        var libbyReturnBook by remember { mutableStateOf<Book?>(null) }
        fun closeLibby() {
            tab = libbyReturnTab
            profilePage = libbyReturnPage
            if (libbyRequested != null) {
                detail = libbyReturnBook
                if (detail == null) catalogDetail = libbyReturnCatalog ?: libbyRequested?.let { CatalogGroup(catalogWorkKey(it), it, listOf(it)) }
            }
        }
        val completedBook by playback.completedBookId.collectAsStateWithLifecycle()
        var launchHandled by rememberSaveable { mutableStateOf(false) }
        // Once per launch: show Now Playing for the unfinished book that was just restored, unless an install link or another screen has the foreground.
        LaunchedEffect(startupReady, restoredBook, playerBook, installUrl, releaseKey, marketplaceOpen, detail) {
            if (launchHandled) return@LaunchedEffect
            val otherOpen = marketplaceOpen || detail != null || releaseKey != null
            if (shouldAutoOpenPlayer(launchHandled, restoredBook, installUrl, otherOpen, releaseKey)) {
                if (playerBook?.id == restoredBook) { playerOpen = true; launchHandled = true }
            }
            else if (installUrl != null || otherOpen || playerOpen || startupReady) launchHandled = true
        }
        LaunchedEffect(completedBook) {
            completedBook?.let { id ->
                app.library.dao.book(id)?.let { finished ->
                    playerOpen = false
                    catalogDetail = null
                    launchHandled = true
                    detail = finished.copy(finished = true)
                }
                playback.acknowledgeCompletion(id)
            }
        }
        var discoveryTarget by remember { mutableStateOf<DiscoveryTarget?>(null) }
        var librarySeriesTarget by remember { mutableStateOf<DiscoveryTarget?>(null) }
        librarySeriesTarget?.let { target -> RelatedBooksSheet(app, target,
            onDismiss = { librarySeriesTarget = null }, onOpenBook = { catalogDetail = it },
            onPlay = { playback.play(it); librarySeriesTarget = null; playerOpen = true }) }
        var discoverySeed by remember { mutableStateOf<CatalogBook?>(null) }
        var discoveryExplore by remember { mutableStateOf(false) }
        var discoveryQuery by rememberSaveable { mutableStateOf<String?>(null) }
        var discoverySearchRequest by rememberSaveable { mutableIntStateOf(0) }
        var localReleaseRequest by remember { mutableStateOf<String?>(null) }
        val effectiveReleaseKey = localReleaseRequest ?: releaseKey
        LaunchedEffect(effectiveReleaseKey) { if (effectiveReleaseKey != null) { tab = 1; playerOpen = false; launchHandled = true } }
        // Registered before the tab content, so screens with their own back handling (Discover views, Series picks) take precedence.
        BackHandler(enabled = !playerOpen && tab != 0) { if (tab == 2 && profilePage == "Libby") closeLibby() else if (tab == 2 && profilePage != "Profile") profilePage = "Profile" else tab = 0 }
        BackHandler(enabled = !playerOpen && tab == 0 && libraryDownloads) { libraryDownloads = false }
        BackHandler(enabled = !playerOpen && tab == 0 && !libraryDownloads && librarySearchOpen) { librarySearchOpen = false; libraryQuery = "" }
        var busy by remember { mutableStateOf(false) }
        var sourceInstall by remember { mutableStateOf<SourceInstallRequest?>(null) }
        var downloadSeed by remember { mutableStateOf("") }
        var downloadTitle by remember { mutableStateOf("") }
        var selectedDownloadKind by remember { mutableStateOf(TransferKind.HTTP) }
        fun savedMessage(id: String) { scope.launch {
            if (snackbar.showSnackbar("Added to library", actionLabel = "Choose lists", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed)
                listsBook = app.library.dao.book(id)
        } }
        fun message(text: String) { scope.launch { snackbar.showSnackbar(text) } }
        fun task(block: suspend () -> Unit) { scope.launch { busy = true; try { block() } catch (e: Exception) { if (e is CancellationException) throw e; message(e.message ?: "This action could not finish. Please try again.") } finally { busy = false } } }
        if (listSelectorOpen) LibraryListSelectorSheet(books, libraryLists, libraryMemberships, selectedListId,
            onDismiss = { listSelectorOpen = false }, onSelect = { selectedListId = it; listSelectorOpen = false },
            onCreate = { name -> task { app.library.createList(name) } }, onRename = { id, name -> task { app.library.renameList(id, name) } },
            onDelete = { id -> task { app.library.deleteList(id) } })
        listsBook?.let { book -> BookListsDialog(book.title, libraryLists,
            libraryMemberships.filter { it.bookId == book.id }.map { it.listId }.toSet(),
            onDismiss = { listsBook = null }, onSave = { ids -> task { app.library.setBookLists(book.id, ids) } },
            onCreate = { name -> task { app.library.createList(name) } }) }
        suspend fun deleteAudio(book: Book) {
            val related = (app.transfers.jobs.value.filter {
                it.id == book.acquisitionId || (it.source == book.acquisitionUri && it.title == book.title)
            }.map { it.id } + book.tracks.mapNotNull { AudibleEncryptedPlayback.jobId(it.uri) }).toSet()
            // Wait for transfer completion/cancellation before deleting, so a late handoff cannot recreate audio.
            related.forEach(app.transfers::cancel)
            check(withTimeoutOrNull(30_000) { app.transfers.jobs.first { jobs -> jobs.none { it.id in related && it.state !in TransferStates.terminal } } } != null) { "A download is still finishing. Try again shortly." }
            if (player.bookId == book.id) playback.stop()
            var current = app.library.dao.book(book.id) ?: return
            app.library.dao.save(current.copy(durationMs = lengthOf(current), sizeBytes = sizeOf(current)))
            val encryptedJobs = current.tracks.mapNotNull { AudibleEncryptedPlayback.jobId(it.uri) }.distinct()
            if (encryptedJobs.isNotEmpty()) {
                encryptedJobs.forEach { jobId ->
                    app.transfers.removeEncryptedAudio(jobId)
                    app.library.forgetEncryptedAudio(jobId)
                }
                current = app.library.dao.book(book.id) ?: return
            }
            val remainingOffline = current.tracks.filter { it.offlinePackage && !AudibleEncryptedPlayback.owns(it.uri) }
            if (remainingOffline.isNotEmpty()) {
                app.transfers.removeOffline(current.acquisitionId ?: error("This offline package has no download reference."),
                    protectedPackage = remainingOffline.any { app.audibleOffline.owns(it.uri) || app.nativeSources.ownsProtectedUri(it.uri) })
                app.library.dao.updateTracks(current.id, current.tracks.filter { !it.offlinePackage || AudibleEncryptedPlayback.owns(it.uri) })
            }
            current = app.library.dao.book(book.id) ?: return
            app.library.removeAudio(current)
            related.forEach(app.transfers::dismiss)
        }
        fun deleteDownloadedAudio(book: Book) { task {
            deleteAudio(book)
            message("Downloaded audio deleted. Saved book and listening history kept.")
        } }
        suspend fun removeLibraryBook(book: Book) {
            val members = app.library.identityMemberIds(setOf(book.id))
            val records = members.mapNotNull { app.library.dao.book(it) }
            val related = app.transfers.jobs.value.filter { job -> records.any { current ->
                job.id == current.acquisitionId || (job.source == current.acquisitionUri && job.title == current.title)
            } }.map { it.id }.toSet()
            related.forEach(app.transfers::cancel)
            check(withTimeoutOrNull(30_000) { app.transfers.jobs.first { jobs -> jobs.none { it.id in related && it.state !in TransferStates.terminal } } } != null) { "A download is still finishing. Try again shortly." }
            if (player.bookId in members) playback.stop()
            records.forEach { current ->
                app.library.dao.removeBook(current)
                ListeningHistory.get(context).removeBook(current.id)
            }
        }
        suspend fun setFinished(book: Book, finished: Boolean) {
            if (finished && player.bookId == book.id) playback.pause()
            app.library.setFinished(book.id, finished)
            val current = app.library.dao.book(book.id) ?: return
            app.nativeSources.playback(current)?.record(NativePlaybackEvent(current.id, current.trackIndex, current.positionMs,
                finished = finished, intent = if (finished) "finished" else "unfinished", eventAt = System.currentTimeMillis()))
        }
        val changeCoverArt = rememberChangeCoverArt(app.library.dao, app.sources, ::message)
        var pendingLibraryFileDeletion by remember { mutableStateOf<List<Book>?>(null) }
        fun libraryAction(selected: List<Book>, action: LibraryAction) {
            if (action == LibraryAction.COVER) { selected.singleOrNull()?.let { changeCoverArt(it.id) }; return }
            if (action == LibraryAction.DELETE_FILES) { pendingLibraryFileDeletion = selected; return }
            task {
            var completed = 0
            val failures = mutableListOf<String>()
            for (book in selected) try {
                when (action) {
                LibraryAction.COVER -> Unit
                LibraryAction.FINISHED -> setFinished(book, true)
                LibraryAction.UNREAD -> setFinished(book, false)
                LibraryAction.DELETE_FILES -> Unit
                LibraryAction.REMOVE -> removeLibraryBook(book)
                }
                completed++
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                failures += "${book.title}: ${e.message ?: "Could not finish"}"
            }
            if (failures.isNotEmpty()) {
                message("$completed of ${selected.size} books updated. ${failures.size} need attention. ${failures.first()}")
                return@task
            }
            message(when (action) {
                LibraryAction.COVER -> "Cover art changed"
                LibraryAction.FINISHED -> "Marked ${selected.size} book(s) as finished"
                LibraryAction.UNREAD -> "Marked ${selected.size} book(s) as not finished"
                LibraryAction.DELETE_FILES -> "Downloaded files deleted. Books and listening history kept."
                LibraryAction.REMOVE -> "Removed from library. Audio files kept."
            })
        } }
        fun refreshAudibleLibrary() { task {
            val remote = app.sources.audibleLibrary()
            app.library.mergeSourceBooks(remote.map { it.sourceLibraryBook() }, setOf("audible", AudibleSource.LIBRARY_SOURCE_ID))
            message("Audible library refreshed")
        } }
        var pendingDownload by remember { mutableStateOf<PendingBookDownload?>(null) }
        var preparingDownloads by remember { mutableStateOf(emptySet<String>()) }
        var preparingLibbyWeb by remember { mutableStateOf(emptySet<String>()) }
        fun showDownloads() {
            detail = null
            catalogDetail = null
            libraryDownloads = true
            tab = 0
        }
        val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
        /** Open the selected Web route for this exact queued loan. */
        fun downloadLibbyWithWebPlayer(job: TransferJob) {
            val requested = app.transfers.jobs.value.firstOrNull { it.id == job.id }
            if (!isLiveLibbyWebRecovery(job, requested) || !app.transfers.canPrepareLibbyWebDownload(job.id, job.source) ||
                job.id in preparingLibbyWeb) return
            val request = checkNotNull(requested)
            preparingLibbyWeb = preparingLibbyWeb + request.id
            scope.launch {
                try {
                    // Validate again when the coroutine starts, before refreshing any loan data.
                    if (!isLiveLibbyWebRecovery(request, app.transfers.jobs.value.firstOrNull { it.id == request.id }) ||
                        !app.transfers.canPrepareLibbyWebDownload(request.id, request.source)) return@launch
                    val loans = app.libby.loans()
                    if (!app.transfers.canPrepareLibbyWebDownload(request.id, request.source)) return@launch
                    when (val decision = libbyWebRecoveryDecision(request,
                        app.transfers.jobs.value.firstOrNull { it.id == request.id }, loans)) {
                        LibbyWebRecoveryDecision.Ignore -> Unit
                        LibbyWebRecoveryDecision.RefreshLoans -> message("Refresh your Libby loans before opening this title.")
                        is LibbyWebRecoveryDecision.Open -> LibbyBrowserActivity.openForLoan(context, decision.loan, request.id)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    if (isLiveLibbyWebRecovery(request, app.transfers.jobs.value.firstOrNull { it.id == request.id }) &&
                        app.transfers.canPrepareLibbyWebDownload(request.id, request.source))
                        message("Could not open this Libby loan. Check your connection and try again.")
                }
                finally { preparingLibbyWeb = preparingLibbyWeb - request.id }
            }
        }
        fun startDownload(title: String, reference: String, kind: TransferKind, sourceId: String? = null) {
            if (kind == TransferKind.TORRENT && !app.preferences.state.value.torrentChoiceMade && !app.torBox.isAuthenticated()) {
                torrentChoice = PendingBookDownload(title, reference, kind, sourceId)
                return
            }
            if (app.preferences.destination == null) {
                pendingDownload = PendingBookDownload(title, reference, kind, sourceId)
                return
            }
            check(kind != TransferKind.TORBOX || app.torBox.isAuthenticated()) { "Connect TorBox in Profile first." }
            val jobId = app.transfers.enqueue(title, reference, kind, sourceId)
            app.transfers.jobs.value.firstOrNull { it.id == jobId && it.libbyDownloadMethod == LibbyDownloadMethod.WEB && it.state == TransferStates.WAITING_LIBBY }?.let(::downloadLibbyWithWebPlayer)
            if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            downloadOpen = false
            showDownloads()
        }
        fun browseLibby(url: String = "https://libbyapp.com/library/${libbyLibrary.key}") {
            context.startActivity(Intent(context, LibbyBrowserActivity::class.java).putExtra("url", url))
        }
        fun downloadLibbyLoan(loan: LibbyLoan, candidate: CatalogBook? = null) { task {
            val acquisition = libbyLoanAcquisition(loan, app.library.dao.allBooks(), app.transfers.jobs.value)
            acquisition.book?.takeIf { it.hasAudio }?.let { playback.play(it); playerOpen = true; return@task }
            if (acquisition.transfer != null) { showDownloads(); return@task }
            val reference = LibbyReference.encode(loan.cardId, loan.id)
            val libbyBooks = books.filter { it.sourceId == "no.deichman.libby" }
            val existing = libbyBooks.firstOrNull { it.acquisitionUri == reference }
                ?: libbyBooks.firstOrNull { it.sourceBookId == "loan:${loan.cardId}:${loan.id}" }
                ?: libbyBooks.firstOrNull {
                    (it.acquisitionUri.isNullOrBlank() || it.acquisitionUri == reference) &&
                        ((loan.libraryKey != null && it.sourceBookId == "${loan.libraryKey}:${loan.id}") || (candidate != null && it.sourceBookId == candidate.id))
                }
                ?: candidate?.let { result ->
                    books.firstOrNull {
                        it.sourceId == result.sourceId && it.sourceBookId == result.id &&
                            (it.acquisitionUri.isNullOrBlank() || it.acquisitionUri == reference)
                    }
                }
            // The card's loan identity, not the shared catalog id, must key the record so a second
            // card saving the same title cannot adopt and overwrite the first card's acquisition.
            val id = existing?.id ?: app.library.add(
                candidate?.libraryBook()?.copy(sourceBookId = "loan:${loan.cardId}:${loan.id}")
                    ?: Book(title = loan.title, author = loan.author, coverUrl = loan.cover,
                        sourceId = "no.deichman.libby", sourceBookId = "loan:${loan.cardId}:${loan.id}"))
            app.library.dao.book(id)?.let { app.library.dao.save(it.copy(acquisitionUri = reference, acquisitionKind = TransferKind.LIBBY.name)) }
            libbyLoansOpen = false
            startDownload(app.library.dao.book(id)?.title ?: loan.title, reference, TransferKind.LIBBY, sourceId = "no.deichman.libby")
        } }
        suspend fun saveCatalog(candidate: CatalogBook) {
            val nativeImport = app.nativeSources[candidate.sourceId]?.catalogImport
            val imported = nativeImport?.importCatalog(candidate)
            val id = app.library.add(imported ?: candidate.libraryBook(), candidate.relatedSourceIds())
            savedMessage(id)
        }
        fun prepareDownload(candidate: CatalogBook, audibleEnhanced: Boolean? = null) {
            fun unavailable(reason: String) { sourceNotice = reason }
            val requestKey = detailDownloadKey(candidate)
            if (requestKey in preparingDownloads) return
            preparingDownloads = preparingDownloads + requestKey
            task { try {
            if (candidate.sourceId == "no.deichman.libby" && app.sources.supportsLibbyLibrarySelection()) {
                val loan = try { if (app.libby.connected) app.libby.loans().filter { libbyLoanMatches(candidate, it) }.singleOrNull() else null }
                    catch (error: CancellationException) { throw error }
                    catch (_: Exception) { null }
                if (loan != null) downloadLibbyLoan(loan, candidate)
                else { libbyRequested = candidate; libbyLoansOpen = true }
                return@task
            }
            val native = app.nativeSources[candidate.sourceId]
            if (native?.downloads != null || native?.offlineDownloads != null) {
                val book = checkNotNull(native.catalogImport) { "This source cannot import catalog books." }.importCatalog(candidate)
                native.downloads?.enqueue(book, app.transfers)
                    ?: native.offlineDownloads!!.enqueue(book, app.transfers)
                showDownloads()
                return@task
            }
            var owned = false
            if (candidate.sourceId in setOf("audible", AudibleSource.LIBRARY_SOURCE_ID)) {
                if (!app.sources.audible.isAuthenticated()) {
                    afterAudible = candidate
                    audibleMarketOpen = true
                    return@task
                }
                if (detailReleaseIsFuture(candidate.releaseDate)) {
                    sourceNotice = "This audiobook is not released yet. Open it in Audible for availability."
                    return@task
                }
                // Require current account authority at the boundary; saved rows are not entitlement.
                app.sources.audible.ensureLibraryConfirmation()
                if (detailReleaseIsFuture(app.sources.audible.confirmedReleaseDate(candidate.id))) {
                    sourceNotice = "This audiobook is not released yet. Open it in Audible for availability."
                    return@task
                }
                owned = app.sources.audible.libraryOwnershipConfirmed(candidate)
                if (!owned) {
                    sourceNotice = if (app.sources.audible.libraryAbsenceConfirmed(candidate))
                        "This book is not in your Audible library. Buy it on Audible, then return here to download it."
                    else "Audible ownership could not be verified for this recording and region. Refresh your Audible library and try again."
                    return@task
                }

            }
            val result = if (candidate.sourceId == "audible" && owned) candidate.copy(sourceId = AudibleSource.LIBRARY_SOURCE_ID) else candidate
            when (val plan = app.sources.resolve(result)) {
                is AcquisitionPlan.Ready -> {
                    val httpSet = plan.items.isNotEmpty() && plan.items.all { it is TransferItem.HttpFile }
                    val item = plan.items.firstOrNull() ?: error("This source returned no audio files.")
                    check(httpSet || plan.items.size == 1) { "This source returned incompatible download types." }
                    val reference: String
                    val kind: TransferKind
                    when (item) {
                        is TransferItem.ProtectedAudio -> {
                            val useProtected = if (DistributionChannel.allowsAudibleDecrypt) audibleEnhanced else true
                            reference = AudibleAudioChoice.parse(item.locator)?.copy(enhanced = useProtected)?.locator ?: item.locator
                            kind = TransferKind.AAXC
                        }
                        is TransferItem.HttpFile -> {
                            if (app.sources.canRefreshDownloads(result.sourceId)) { reference = "${result.sourceId}:${result.id}"; kind = TransferKind.HTTP_SET }
                            else { check(plan.items.size == 1) { "This source cannot refresh chapter downloads." }; reference = item.url; kind = TransferKind.HTTP }
                        }
                        is TransferItem.Stream -> { reference = item.manifestUrl; kind = if (item.format == StreamFormat.HLS) TransferKind.HLS else TransferKind.DASH }
                        is TransferItem.Torrent -> { reference = item.magnetUri ?: error("Torrent-file URLs are not supported yet. Choose a release with a magnet link."); kind = if (settings.useTorBox && torBoxConnected) TransferKind.TORBOX else TransferKind.TORRENT }
                    }
                    val id = books.firstOrNull {
                        it.workKey() == catalogWorkKey(result) &&
                            !(result.sourceId == "audiobookbay" && it.sourceId in setOf("audible", AudibleSource.LIBRARY_SOURCE_ID))
                    }?.id
                        ?: app.library.add(result.libraryBook(), result.relatedSourceIds())
                    app.library.dao.book(id)?.let { app.library.dao.save(it.copy(acquisitionUri = reference, acquisitionKind = kind.name)) }
                    startDownload(app.library.dao.book(id)?.title ?: result.title, reference, kind, result.sourceId)
                }
                is AcquisitionPlan.Unavailable -> unavailable(plan.reason)
                is AcquisitionPlan.ExternalAction -> runCatching { openExternalAction(result.sourceId, plan.url) { context.startActivity(it) } }.onFailure { message("No browser could open this page.") }
                is AcquisitionPlan.Pending -> sourceNotice = "The source is preparing this audiobook. Try again shortly."
            }
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) { unavailable(error.message ?: "Could not prepare this download. Please try again.") }
        finally { preparingDownloads = preparingDownloads - requestKey } }
        }
        var libraryRefreshing by remember { mutableStateOf(false) }
        var pendingFolderScan by rememberSaveable { mutableStateOf(false) }
        suspend fun scanDefaultFolder(): String {
            val folder = checkNotNull(app.preferences.destination) { "Choose an audiobook folder first." }
            return scanLibraryFolder({ app.library.previewFolderRoot(folder) }, app.library::confirmFolderRoot)
        }
        val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            val waiting = pendingDownload
            val scanAfterSelection = pendingFolderScan
            pendingFolderScan = false
            pendingDownload = null
            if (uri != null) task {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                val folder = DocumentFile.fromTreeUri(context, uri)
                check(folder?.canWrite() == true) { "Choose a writable folder." }
                app.preferences.update(app.preferences.state.value.copy(folder = uri.toString(), folderName = folder.name ?: "Audiobooks"))
                if (waiting != null) startDownload(waiting.title, waiting.reference, waiting.kind, waiting.sourceId)
                else if (scanAfterSelection) {
                    libraryRefreshing = true
                    try { message(scanDefaultFolder()) } finally { libraryRefreshing = false }
                } else {
                    val recovery = BackupRepository(app).reconnectSelectedFolder()
                    message(recovery.notice ?: "Download folder selected. Reconnected ${recovery.reconnected} books.")
                }
            }
        }
        fun refreshLibrary() {
            if (libraryRefreshing || pendingFolderScan) return
            val deviceOnly = libraryFilter == "On device"
            val cloudOnly = libraryFilter == "In cloud"
            if (cloudOnly && (cloudState.connection?.connected != true || cloudState.connection?.libraryId == null)) {
                tab = 2
                profilePage = "source:audiobookshelf"
                return
            }
            if (deviceOnly && app.preferences.destination == null) {
                pendingFolderScan = true
                folderPicker.launch(null)
                return
            }
            libraryRefreshing = true
            scope.launch {
                var folderFailure: String? = null
                try {
                    val steps = mutableListOf<Pair<String, suspend () -> String>>()
                    if (!cloudOnly && app.preferences.destination != null) steps += "Audiobook folder" to {
                        try { scanDefaultFolder() }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (error: Exception) {
                            folderFailure = error.message ?: "Could not scan audiobook folder."
                            "Audiobook folder scan did not finish."
                        }
                    }
                    if (!deviceOnly && !cloudOnly && app.sources.audible.signedInMarket() != null) steps += "Audible" to {
                        val remote = app.sources.audibleLibrary()
                        app.library.mergeSourceBooks(remote.map { it.sourceLibraryBook() }, setOf("audible", AudibleSource.LIBRARY_SOURCE_ID))
                        "Audible library refreshed."
                    }
                    if (!deviceOnly && app.audiobookshelf.state.value.connection?.connected == true) steps += "Audiobookshelf" to {
                        if (cloudOnly) {
                            val count = app.audiobookshelf.importSelectedLibrary()
                            app.audiobookshelf.syncNow()
                            "Synced $count Audiobookshelf books. Audio stays on the server until downloaded."
                        } else {
                            app.audiobookshelf.syncNow()
                            "Audiobookshelf listening progress synced."
                        }
                    }
                    val results = refreshLibrarySteps(steps)
                    if (folderFailure == null) message(results.joinToString(" ").ifBlank { "No connected libraries or audiobook folder to refresh." })
                    else results.filterNot { it == "Audiobook folder scan did not finish." }.joinToString(" ").takeIf { it.isNotBlank() }?.let(::message)
                } finally { libraryRefreshing = false }
                folderFailure?.let { failure ->
                    val result = snackbar.showSnackbar("$failure Try again or choose the folder again.",
                        actionLabel = "Choose folder", duration = SnackbarDuration.Long)
                    if (result == SnackbarResult.ActionPerformed && !libraryRefreshing && !pendingFolderScan) {
                        pendingFolderScan = true
                        folderPicker.launch(app.preferences.destination)
                    }
                }
            }
        }
        LaunchedEffect(pendingDownload) {
            if (pendingDownload != null) folderPicker.launch(app.preferences.destination)
        }
        var importAudioOpen by rememberSaveable { mutableStateOf(false) }
        var folderRootImportOpen by rememberSaveable { mutableStateOf(false) }
        var folderImportPreview by remember { mutableStateOf<FolderImportPreview?>(null) }
        val bookFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) task {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                folderImportPreview = app.library.previewBookFolder(uri)
            }
        }
        val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) task {
                uris.forEach { context.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                val count = app.library.importFiles(uris)
                message(if (count == 0) "These files are already in your library" else "Added $count audiobook${if (count == 1) "" else "s"}")
            }
        }
        var relinkId by rememberSaveable { mutableStateOf<String?>(null) }
        val relinkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            val id = relinkId; relinkId = null
            if (id != null && uris.isNotEmpty()) task {
                uris.forEach { context.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                if (player.bookId == id) playback.stop()
                app.library.relink(id, uris)
                message(context.getString(R.string.relink_done))
            }
        }
        val sourcePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) task {
                val json = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val buffer = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(8192)
                        while (buffer.size() <= 131_072) { val n = input.read(chunk); if (n < 0) break; buffer.write(chunk, 0, n) }
                        val bytes = buffer.toByteArray()
                        check(bytes.size <= 131_072) { "Source packages must be smaller than 128 KB." }
                        bytes.toString(Charsets.UTF_8)
                    } ?: error("Cannot read this source package.")
                }
                sourceInstall = SourceInstallRequest(json, app.sources.preview(json), SourceStore.ORIGIN_FILE, app.sources.replacementOf(json))
            }
        }
        LaunchedEffect(player.error) { player.error?.let { snackbar.showSnackbar(it); playback.clearError() } }
        var miniPlayerBounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
        var miniCoverBounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
        val playerSheetState = remember { PlayerSheetState() }
        var playerArtworkTint by remember(playerBook?.coverUrl) { mutableStateOf<Color?>(null) }
        val playerCovering by remember { derivedStateOf { playerOpen || playerSheetState.visible } }
        val backgroundCovered = rememberUpdatedState(playerCovering)
        val frozenMiniPosition = remember(playerOpen, player.bookId) { position.value }
        val bottomNavigation: @Composable (Modifier) -> Unit = { modifier ->
                NavigationBar(modifier = modifier, containerColor = colors.surfaceContainerHigh, tonalElevation = 0.dp) {
                    listOf("Library" to Icons.AutoMirrored.Rounded.MenuBook, "Discover" to Icons.Rounded.Explore, "Profile" to Icons.Rounded.PersonOutline).forEachIndexed { i, (label, icon) ->
                        NavigationBarItem(selected = tab == i, onClick = {
                            if (tab == i && i == 1 && (exploreSearchSession.destinationOpen || exploreSearchSession.activeQuery.isNotBlank())) {
                                exploreSearchSession.destinationOpen = false
                                exploreSearchSession.clear()
                            } else if (tab == i) {
                                // Reset only the reselected destination, including its saved nested navigation.
                                pageState.removeState(pageKey)
                                when (i) {
                                    0 -> {
                                        libraryDownloads = false; libraryFilter = "All"
                                        libraryQuery = ""; librarySearchOpen = false
                                        libraryRoot++
                                    }
                                    1 -> {
                                        discoveryTarget = null; discoverySeed = null; discoveryExplore = false
                                        discoverySearchRequest = 0
                                        exploreSearchSession.destinationOpen = false
                                        exploreSearchSession.awaySinceMs = null
                                        discoveryRoot++
                                    }
                                    2 -> { profilePage = "Profile"; profileRoot++ }
                                }
                            } else tab = i
                        }, icon = {
                            Crossfade(targetState = tab == i, animationSpec = tween(120), label = "Tab icon") { selected ->
                                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                                    if (i == 2) FrogArtwork(Modifier.size(22.dp), tint = LocalContentColor.current,
                                        contentDescription = null, outlined = !selected)
                                    else Icon(if (selected) icon else if (i == 0) Icons.AutoMirrored.Outlined.MenuBook else Icons.Outlined.Explore, null)
                                }
                            }
                        }, label = { Text(label) })
                    }
                }
        }
        val backOwner = LocalOnBackPressedDispatcherOwner.current!!
        val backgroundBackOwner = remember(backOwner) { object : OnBackPressedDispatcherOwner {
            override val lifecycle get() = backOwner.lifecycle
            override val onBackPressedDispatcher = OnBackPressedDispatcher()
        } }
        // Keep Library/Discover laid out before exit. Remounting it on minimize delays the first frame.
        if (launchHandled) CompositionLocalProvider(LocalUpdateScreenUncovered provides !playerCovering, LocalOnBackPressedDispatcherOwner provides
            if (playerCovering) backgroundBackOwner else backOwner, LocalDetailSnackbar provides snackbar,
            LocalDetailLibbyLoanDownload provides { loan, candidate -> downloadLibbyLoan(loan, candidate) },
            LocalDetailLoanManagement provides { candidate -> if (app.sources.isTrustedLibby(candidate.sourceId)) { libbyRequested = candidate; libbyLoansOpen = true } }) {
          Box(Modifier.fillMaxSize().then(if (playerCovering) Modifier.clearAndSetSemantics {} else Modifier)
              .focusProperties { canFocus = !playerCovering }.onPreviewKeyEvent { playerCovering }
              .pointerInput(Unit) {
                  awaitPointerEventScope {
                      val blocked = mutableSetOf<androidx.compose.ui.input.pointer.PointerId>()
                      while (true) {
                          val event = awaitPointerEvent(PointerEventPass.Initial)
                          event.changes.forEach { change ->
                              // A mini-player drag began before the overlay appeared; preserve
                              // that pointer while blocking new gestures on covered pages.
                              if (change.pressed && !change.previousPressed && backgroundCovered.value) blocked.add(change.id)
                              if (change.id in blocked) change.consume()
                              if (!change.pressed) blocked.remove(change.id)
                          }
                      }
                  }
              }) {
          Scaffold(containerColor = colors.background, snackbarHost = { SnackbarHost(snackbar) }, topBar = {
            if (tab == 0) LibraryTopBar(searchOpen = librarySearchOpen && !libraryDownloads,
                onSearch = { val close = librarySearchOpen && !libraryDownloads; libraryDownloads = false; librarySearchOpen = !close; if (close) libraryQuery = "" },
                onImport = { importAudioOpen = true }, listSelector = {
                    TextButton(onClick = { listSelectorOpen = true }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                        Text(when (selectedListId) { null -> "All lists"; "default" -> "Default"; else -> libraryLists.firstOrNull { it.id == selectedListId }?.name ?: "All lists" },
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelMedium)
                        Icon(Icons.Rounded.ExpandMore, null, Modifier.size(16.dp))
                    }
                })
            else if (tab == 1 && (discoveryState.agendaVisible || discoveryState.picker.open || exploreSearchSession.destinationOpen)) Unit
            else if (tab == 1) DiscoverTopBar { discoverySearchRequest++ }
            else TopAppBar(title = { Text(when (tab) { 0 -> "Library"; 1 -> "Discover"; else -> app.nativeSourceUi[profilePage.removePrefix("source:")]?.title ?: profilePage }, fontWeight = FontWeight.SemiBold) },
                navigationIcon = { if (tab == 2 && profilePage != "Profile") IconButton(onClick = { if (profilePage == "Libby") closeLibby() else { profilePage = "Profile" } }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, if (profilePage == "Libby") when (libbyReturnTab) { 0 -> "Back to Library"; 1 -> "Back to Explore"; else -> "Back to Sources" } else "Back to Profile") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background))
        }, bottomBar = {
            Column {
                val previewController = LocalBookPreviews.current
                val previewState = if (previewController != null) previewController.state.collectAsStateWithLifecycle().value else BookPreviewState()
                if (previewState.active && !playerCovering) SampleMiniPlayer(previewState,
                    onClick = {
                        previewState.book?.let { sample ->
                            detail = null
                            catalogDetail = CatalogGroup(catalogWorkKey(sample), sample, listOf(sample))
                        }
                    }, onToggle = { previewController?.toggleCurrent() }, onDismiss = { previewController?.dismiss() })
                else if (player.bookId != null) MiniPlayer(player, playerBook, { if (playerOpen) frozenMiniPosition else position.value }, onClick = { playerOpen = true }, onToggle = playback::toggle, onRewind = { playback.skip(-SeekPreference.get(context).state.value.backSeconds * 1000L) }, onCoverBounds = { miniCoverBounds = it }, hideCover = playerCovering, onContainerBounds = { miniPlayerBounds = it }, dragModifier = Modifier.playerMiniSheetDrag(playerSheetState) { playerOpen = true }, onCoverTint = { playerArtworkTint = it })
                bottomNavigation(Modifier.graphicsLayer { alpha = if (playerCovering) 0f else 1f })
            }
        }) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                pageState.SaveableStateProvider(pageKey) {
                when (tab) {
                    0 -> Column {
                        LibraryFilters(libraryDownloads, activeTransferCount, libraryFilter,
                            onFilter = { libraryFilter = it; libraryDownloads = false }, onDownloads = { libraryDownloads = !libraryDownloads })
                        if (librarySearchOpen && !libraryDownloads) LibrarySearch(libraryQuery) { libraryQuery = it }
                        if (libraryDownloads) TransferJobsHost(app.transfers.jobs) { transfers -> DownloadsScreen(transfers, books, onPlay = { playback.play(it); playerOpen = true }, onDiscover = { tab = 1 },
                            onPause = app.transfers::pause, onResume = { id ->
                                if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                                app.transfers.resume(id)
                                app.transfers.jobs.value.firstOrNull { it.id == id && it.libbyDownloadMethod == LibbyDownloadMethod.WEB && it.state == TransferStates.WAITING_LIBBY }?.let(::downloadLibbyWithWebPlayer)
                            },
                            onCancel = app.transfers::cancel, onSelection = app.transfers::selectFiles, onChangeCover = changeCoverArt, onDeleteDownload = ::deleteDownloadedAudio,
                            libbyRecoveryUrl = { libbyRecoveryUrls[it.source] },
                            onOpenLibby = { url -> openLibbyApp(url, { context.startActivity(it) }, { browseLibby(it) }) },
                            onLibbyWebDownload = ::downloadLibbyWithWebPlayer, libbyWebPreparing = preparingLibbyWeb,
                            bookActions = { book, dismiss -> app.nativeSourceUi.values.forEach { it.BookMenuItems(book, { prepareDownload(book.discoveryBook()) }, dismiss) } }, bookStatus = { book -> app.nativeSourceUi.values.forEach { it.BookStatus(book) } }) }
                        else LibraryScreen(books, follows, settings.librarySort, onSort = { app.preferences.update(settings.copy(librarySort = it, librarySortDescending = it.defaultDescending)) }, onBook = { detail = it },
                            selectedListId = selectedListId, lists = libraryLists, memberships = libraryMemberships, onManageBookLists = { listsBook = it },
                            onMoveBook = app.library::moveBookBetweenLists,
                            onCreateList = { name -> task {
                                app.library.createList(name)
                                message("List created. Long-press a book and choose Manage lists.")
                            } },
                            currentBookId = player.bookId, releaseEntries = homeReleaseEntries,
                            onOpenRelease = { entry -> catalogDetail = CatalogGroup(entry.workKey, entry.book, listOf(entry.book)) },
                            onOpenAgenda = { localReleaseRequest = "agenda"; tab = 1 },
                            descending = settings.librarySortDescending ?: settings.librarySort.defaultDescending,
                            onDirection = { app.preferences.update(settings.copy(librarySortDescending = it)) }, searchActive = librarySearchOpen,
                            onPlay = { playback.play(it); playerOpen = true }, filter = libraryFilter, query = libraryQuery,
                            onClearQuery = { libraryQuery = "" }, onShowAll = { libraryFilter = "All" }, onDiscover = { discoveryExplore = true; tab = 1 }, onUnfollow = { task { app.library.dao.unfollow(it) } },
                            onBrowseFollow = { discoveryTarget = discoveryFollows(listOf(it)).firstOrNull(); tab = 1 },
                            onBrowseSeries = { name, author -> librarySeriesTarget = DiscoveryTarget("series", name, author) }, onLibraryAction = ::libraryAction,
                            sourceNames = sources.associate { it.id to it.name }, refreshing = libraryRefreshing, onRefresh = ::refreshLibrary,
                            cloudConnected = cloudState.connection?.connected == true, suggestionsEnabled = settings.librarySuggestions, playerOpen = playerOpen,
                            // The save control reports the outcome itself, so repository failures must reach it uncaught.
                            onSaveSuggestedList = { name, bookIds -> app.library.createSuggestedList(name, bookIds) }, onConnectCloud = {
                                if (cloudState.connection?.connected == true && cloudState.connection?.libraryId != null) refreshLibrary()
                                else { tab = 2; profilePage = "source:audiobookshelf" }
                            },
                            bookActions = { book, dismiss -> app.nativeSourceUi.values.forEach { it.BookMenuItems(book, { prepareDownload(book.discoveryBook()) }, dismiss) } },
                            onSearchExplore = { query -> discoveryTarget = null; discoverySeed = null; discoveryQuery = query; discoveryExplore = true; tab = 1 })
                    }
                    1 -> if (discoverySources.isEmpty()) Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
                        Text("Choose a source to discover books", style = MaterialTheme.typography.headlineSmall)
                        Text("Your saved books and downloads are still in Library.", modifier = Modifier.padding(vertical = 12.dp))
                        Button(onClick = { tab = 2; profilePage = "Sources" }) { Text("Choose sources") }
                    } else CompositionLocalProvider(LocalDetailSnackbar provides snackbar, LocalDetailDownloads provides DetailDownloadActions(preparingDownloads, ::showDownloads, { book, enhanced -> prepareDownload(book, enhanced) },
                importAudio = { detail = null; catalogDetail = null; importAudioOpen = true },
                chooseDownloadFolder = { folderPicker.launch(app.preferences.destination) },
                onPlayBook = { playback.play(it); detail = null; catalogDetail = null; playerOpen = true })) { DiscoveryHome(app, discoverySources, books, follows, retainedState = discoveryState,
                        exploreSearchSession = exploreSearchSession, requestedRelease = effectiveReleaseKey, onReleaseConsumed = { localReleaseRequest = null; onReleaseConsumed() },
                        active = !playerCovering && detail == null && catalogDetail == null && !marketplaceOpen &&
                            !audibleMarketOpen && passwordSource == null && !downloadOpen && !libbyLibraryOpen, onSave = { result -> task {
                        saveCatalog(result)
                    } }, onFollow = { author -> task { app.library.dao.follow(Follow("author", author)); message("Following $author") } }, onDownload = { prepareDownload(it) }, onCheckAudibleLibrary = { refreshAudibleLibrary() },
                        onFollowSeries = { series -> task { app.library.dao.follow(Follow("series", discoverySeries(series) ?: series)); message("Following $series") } },
                        onUnfollow = { follow -> task { app.library.dao.unfollow(follow) } },
                        searchRequest = discoverySearchRequest, requestedTarget = discoveryTarget, requestedSeed = discoverySeed, requestedExplore = discoveryExplore, requestedQuery = discoveryQuery, onRequestConsumed = { discoveryTarget = null; discoverySeed = null; discoveryExplore = false; discoveryQuery = null },
                        onSignIn = { id -> when { id == "audible" -> audibleMarketOpen = true; id in app.nativeSourceUi -> { profilePage = "source:$id"; tab = 2 }; else -> passwordSource = sources.firstOrNull { it.id == id } } },
                        onPlay = { playback.play(it); playerOpen = true }) }
                    2 -> app.nativeSourceUi[profilePage.removePrefix("source:")]?.let { nativeUi ->
                        CompositionLocalProvider(LocalDetailSnackbar provides snackbar, LocalDetailDownloads provides DetailDownloadActions(preparingDownloads, ::showDownloads,
                            { book, enhanced -> prepareDownload(book, enhanced) },
                            chooseDownloadFolder = { folderPicker.launch(app.preferences.destination) },
                            onPlayBook = { playback.play(it); detail = null; catalogDetail = null; playerOpen = true })) {
                            nativeUi.Management(padding, player.bookId.takeIf { player.playing || player.loading },
                                onPlay = { playback.play(it); playerOpen = true }, onDownload = { book -> task {
                                    val native = app.nativeSources[book.sourceId]
                                    native?.downloads?.enqueue(book, app.transfers)
                                        ?: native?.offlineDownloads?.enqueue(book, app.transfers)
                                        ?: error("This source cannot download audio.")
                                } })
                        }
                    } ?: when (profilePage) {
                        "Libby" -> TransferJobsHost(app.transfers.jobs) { transfers -> LibbyManagementScreen(app.libby, libbyLibrary.name,
                            onConnectionChanged = { libbyConnected = it }, onBrowse = { browseLibby() },
                            onLibrary = { libbyLibraryOpen = true },
                            onDownload = { loan -> downloadLibbyLoan(loan, libbyRequested?.takeIf { libbyLoanMatches(it, loan) }) },
                            onOpenLibbyApp = { openLibbyApp(libbyOfficialUrl(libbyRequested, libbyLibrary.key), context::startActivity, ::browseLibby) },
                            onBack = ::closeLibby, selectedTitle = libbyRequested?.takeIf { app.sources.isTrustedLibby(it.sourceId) }, books = books, transfers = transfers,
                            onPlay = { playback.play(it); playerOpen = true }, onDownloads = ::showDownloads,
                            libraries = libbyLibraries, onSyncCards = { app.sources.syncConnectedLibbyLibraries(it) }) }
                        "Sources" -> SourcesScreen(sources, accounts, libbyDownloadMethod = settings.libbyDownloadMethod, onLibbyDownloadMethod = { app.preferences.update(app.preferences.state.value.copy(libbyDownloadMethod = it)) }, libbySingleM4b = settings.libbySingleM4b, onLibbySingleM4b = { app.preferences.update(app.preferences.state.value.copy(libbySingleM4b = it)) }, preferredOrder = sourceOrder, onUpdateSourceOrder = app.sourceOrder::update, onResetSourceOrder = app.sourceOrder::reset, onImportFolder = { folderRootImportOpen = true }, enabledSources = discoverySources.map { it.id }.toSet(), onEnabled = { id, enabled ->
                            if (enabled && app.sources.needsSourceTerms(id)) termsSource = id
                            else {
                                val wasEnabled = app.sources.discoveryEnabled(id)
                                val selected = discoverySources.map { it.id }.toSet()
                                app.sources.selectDiscoverySources(if (enabled) selected + id else selected - id)
                                if (earnsSourceReward(id, wasEnabled, app.sources.discoveryEnabled(id))) {
                                    FrogRewards(app).earn(FrogReward.ENABLE_SOURCE)
                                }
                            }
                        }, nativeUi = app.nativeSourceUi, sourceKinds = app.sources.sourceKindLabels(), onManage = { profilePage = "source:$it" }, canChooseLibbyLibrary = app.sources.supportsLibbyLibrarySelection(), onChooseLibbyLibrary = { libbyLibraryOpen = true }, onLibbyLoans = { libbyRequested = null; libbyLoansOpen = true }, libbyConnected = libbyConnected, libbyNeedsReconnect = app.libby.needsReconnect, onSignIn = { id -> if (id == "audible") { audibleMarketOpen = true } else passwordSource = sources.firstOrNull { it.id == id } },
                            onSignOut = { id -> task { app.sources.signOut(id); message("Signed out") } },
                            publicLibrarySources = sources.filter { app.sources.supportsPublicLibrary(it.id) }.map { it.id }.toSet(),
                            onPublicLibrary = { publicLibrarySource = it },
                            onSyncAudible = { task { val remote = app.sources.audibleLibrary(); app.library.mergeSourceBooks(remote.map { it.sourceLibraryBook() }, setOf("audible", AudibleSource.LIBRARY_SOURCE_ID)); message("Synced ${remote.size} Audible books"); libraryDownloads = false; tab = 0 } },
                            onMarketplace = { marketplaceOpen = true }, onInstall = { sourcePicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }, onRemove = { id -> task { withContext(Dispatchers.IO) { app.sources.remove(id) } } },
                            libbyCardCount = libbyCards.size, libbyLibraryCount = libbyLibraries.size)
                        "Languages" -> LanguageSettingsScreen()
                        "Backup & restore" -> BackupScreen(onSources = { profilePage = "Sources" }) {
                            check(app.transfers.jobs.value.none { it.state !in TransferStates.terminal }) { "Finish or cancel downloads before removing library data." }
                            playback.stop()
                            val removedIds = app.library.dao.allBooks().map { it.id }
                            app.library.clearLibrary()
                            removedIds.forEach { ListeningHistory.get(context).removeBook(it) }
                        }
                        "About & Help" -> AboutHelpScreen(onWelcome = { replayWelcome = true }, plugins = app.sources.supportDiagnostics(), pluginLoadFailures = app.sources.loadProblems.size, libbyLending = libbyLendingDiagnostic)
                        "Appearance & storage", "Playback", "Downloads" -> SettingsPanel(settings, section = profilePage, torBoxConnected = torBoxConnected, onTorBoxConnect = { torBoxSignIn = true },
                            onTorBoxDisconnect = { app.torBox.signOut(); torBoxConnected = false; app.preferences.update(settings.copy(useTorBox = false)) }, onUpdate = app.preferences::update,
                            onFolder = { folderPicker.launch(app.preferences.destination) }, onScan = { folderRootImportOpen = true })
                        else -> ProfileScreen(onPage = { profilePage = it }, onImport = { importAudioOpen = true },
                            updateNotice = { ProfileUpdateNotice(settings.showUpdateNotice) { url ->
                                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                                    .onFailure { message("No browser could open this page.") }
                            } },
                            books = books, activeBookId = player.bookId,
                            current = { HistoryPosition(player.trackIndex, position.value, player.chapters.getOrNull(player.currentChapterIndex)?.title.orEmpty()) },
                            chapters = player.chapters, onReturn = playback::returnToHistory, playing = player.playing,
                            onLink = { downloadTitle = ""; downloadSeed = ""; selectedDownloadKind = TransferKind.HTTP; downloadOpen = true })
                    }
                }
                }
            }
        }
        } }
        if (folderRootImportOpen) FolderLibraryImportDialog(app, onDismiss = { folderRootImportOpen = false })
        if (importAudioOpen) ImportAudioSheet(
            onFolder = { importAudioOpen = false; bookFolderPicker.launch(null) },
            onFiles = { importAudioOpen = false; filePicker.launch(arrayOf("audio/*", "application/mp4", "application/octet-stream")) },
            onRootFolder = { importAudioOpen = false; folderRootImportOpen = true },
            onDismiss = { importAudioOpen = false })
        folderImportPreview?.let { preview -> FolderImportReview(preview,
            onImport = { title, author -> folderImportPreview = null; task {
                val count = app.library.importBookFolder(preview, title, author)
                message(if (count == 0) "This folder contains audio already in your library" else "Added audiobook")
            } }, onDismiss = { folderImportPreview = null }) }
        LaunchedEffect(libbyLoansOpen) { if (libbyLoansOpen) {
            libbyReturnTab = tab; libbyReturnPage = if (profilePage == "Libby") "Sources" else profilePage
            libbyReturnCatalog = catalogDetail; libbyReturnBook = detail
            detail = null; catalogDetail = null; tab = 2; profilePage = "Libby"; libbyLoansOpen = false
        } }
        if (libbyLibraryOpen) LibbyLibrarySheet(
            libbyLibraries,
            connectedLibraryKeys = libbyCards.mapNotNull { it.libraryKey }.toSet(),
            search = app.sources::searchLibbyLibraries,
            onAdd = { app.sources.addLibbyLibrary(it) },
            onRemove = app.sources::removeLibbyLibrary,
            onDismiss = { libbyLibraryOpen = false },
        )
        publicLibrarySource?.let { sourceId -> PublicLibrarySheet(app, sourceId, sources.firstOrNull { it.id == sourceId }?.name ?: sourceId, onDismiss = { publicLibrarySource = null }) }
        torrentChoice?.let { waiting ->
            AlertDialog(onDismissRequest = { torrentChoice = null }, title = { Text(stringResource(R.string.ui_how_would_you_like_to_download_6c9757)) },
                text = { Text(stringResource(R.string.ui_download_torrents_directly_on_this_phone_or_c_d64470)) },
                confirmButton = { TextButton(onClick = { torrentChoice = null; afterTorBox = waiting; torBoxSignIn = true }) { Text(stringResource(R.string.ui_connect_torbox_8df1d9)) } },
                dismissButton = { TextButton(onClick = {
                    torrentChoice = null
                    app.preferences.update(app.preferences.state.value.copy(torrentChoiceMade = true))
                    startDownload(waiting.title, waiting.reference, waiting.kind, waiting.sourceId)
                }) { Text(stringResource(R.string.ui_download_on_this_phone_6fed9f)) } })
        }
        if (torBoxSignIn) TorBoxSignIn(onDismiss = { torBoxSignIn = false; afterTorBox = null }, onSignIn = { key ->
            app.torBox.signIn(key)
            torBoxConnected = true
            app.preferences.update(app.preferences.state.value.copy(useTorBox = true, torrentChoiceMade = true))
            afterTorBox?.let { startDownload(it.title, it.reference, TransferKind.TORBOX, it.sourceId) }
            afterTorBox = null
            message("TorBox connected. New torrent downloads will use TorBox.")
        })
        termsSource?.let { id -> SourceTermsDialog(sources.firstOrNull { it.id == id }?.name ?: id, onDismiss = { termsSource = null }, onAccept = {
            app.sources.acceptSourceTerms(id); app.sources.selectDiscoverySources(discoverySources.map { it.id }.toSet() + id); termsSource = null }) }
        passwordSource?.let { source -> SourcePasswordSignIn(source.name, app.sources.allowedHosts(source.id).joinToString(), onDismiss = { passwordSource = null }, onSignIn = { username, password -> app.sources.signIn(source.id, username, password); message("Signed in to ${source.name}") }) }
        if (marketplaceOpen) MarketplaceScreen(sources, onInstall = { json, origin ->
            task { sourceInstall = SourceInstallRequest(json, app.sources.preview(json), origin, app.sources.replacementOf(json)) }
        }, onDismiss = { marketplaceOpen = false }, initialUrl = installUrl, onInitialUrlConsumed = onInstallUrlConsumed,
            onImport = { sourcePicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) })
        WelcomeSessionHost(visible = (replayWelcome || (welcome.pending && player.bookId == null)) && startupReady &&
            installUrl == null && !marketplaceOpen && !playerOpen) { clearSession ->
            WelcomeScreen(app, replayWelcome, onClose = { discover ->
                clearSession()
                if (replayWelcome) replayWelcome = false else tab = if (discover) 1 else 0
            }, onAudible = { audibleMarketOpen = true },
                activeBookId = player.bookId.takeIf { player.playing || player.loading },
                onPlayBook = { playback.play(it); playerOpen = true }, onDownloadBook = { book -> task {
                    val native = app.nativeSources[book.sourceId]
                    native?.downloads?.enqueue(book, app.transfers)
                        ?: native?.offlineDownloads?.enqueue(book, app.transfers)
                        ?: error("This source cannot download audio.")
                } })
        }
        if (audibleMarketOpen) AudibleSignInDialog(onDismiss = { audibleMarketOpen = false }, onSignIn = { market, profile ->
            audibleMarketOpen = false
            task { audibleLogin = app.sources.audible.beginLogin(market, profile) }
        })
        audibleLogin?.let { login -> OfficialSourceSignIn(login.url, login.allowedLoginHosts,
            isCallback = { url -> Uri.parse(url).let { it.host == login.callbackHost && it.path == "/ap/maplanding" } },
            onComplete = { url ->
                app.sources.completeAudibleLogin(url)
                val waiting = afterAudible; afterAudible = null
                if (waiting != null) prepareDownload(waiting) else message("Signed in to Audible")
            },
            onDismiss = { audibleLogin = null }) }
        sourceNotice?.let { notice -> AlertDialog(onDismissRequest = { sourceNotice = null }, title = { Text(stringResource(R.string.ui_audio_availability_bc9d34)) },
            text = { Text(notice) }, confirmButton = { TextButton(onClick = { sourceNotice = null }) { Text(stringResource(R.string.ui_close_7d9eb7)) } }) }
        sourceInstall?.let { (json, permissions, origin, replaces) ->
            AlertDialog(onDismissRequest = { sourceInstall = null }, title = { Text(stringResource(R.string.ui_install_this_source_8e8a24)) },
                text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (replaces != null) Text(stringResource(R.string.ui_replaces_installed_source,
                        replaces.name, replaces.version.ifBlank { "?" }, SourceStore.originLabel(replaces.origin)) +
                        if (replaces.origin != origin) "\n" + stringResource(R.string.ui_replaces_installed_source_signout) + "\n\n" else "\n\n")
                    Text("Domains:\n${permissions.domains.joinToString("\n")}\n\nCapabilities:\n${permissions.capabilities.joinToString("\n")}${if (permissions.allowsExternalImages) "\nCover images from other public HTTPS hosts" else ""}\n\nThis plugin uses the app’s source runtime. Sign-in credentials are sent only to its declared login domains; downloaded files are managed by the app.") } },
                confirmButton = { TextButton(onClick = { sourceInstall = null; task { val source = app.sources.install(json, origin); message("Installed ${source.name}") } }) { Text(stringResource(R.string.ui_install_source_0e4d67)) } },
                dismissButton = { TextButton(onClick = { sourceInstall = null }) { Text(stringResource(R.string.ui_cancel_19766e)) } })
        }
        if (downloadOpen) DownloadDialog(downloadTitle, downloadSeed, selectedDownloadKind, settings.folder != null, torBoxConnected, onDismiss = { downloadOpen = false }) { title, source, kind ->
            try { startDownload(title, source, kind) } catch (e: Exception) { message(e.message ?: "Could not start the download") }
        }
        detail?.let { original ->
            val book = books.firstOrNull { it.id == original.id } ?: original
            CompositionLocalProvider(LocalDetailSnackbar provides snackbar, LocalDetailDownloads provides DetailDownloadActions(preparingDownloads, ::showDownloads, { book, enhanced -> prepareDownload(book, enhanced) },
                importAudio = { detail = null; catalogDetail = null; importAudioOpen = true },
                chooseDownloadFolder = { folderPicker.launch(app.preferences.destination) },
                onPlayBook = { playback.play(it); detail = null; catalogDetail = null; playerOpen = true })) {
            BookDetailSheet(onDismiss = {
                if (returnToPlayerFrom == original.id && playerBook != null) playerOpen = true
                returnToPlayerFrom = null
                detail = null
            }) {
                BookDetail(app, book, discoverySources, books, follows, taste,
                    onSave = { task { savedMessage(app.library.add(book)) } },
                    onManageLists = { listsBook = book },
                    onSeriesPlay = { playback.play(it); detail = null; playerOpen = true },
                    onRelink = { relinkId = book.id; relinkPicker.launch(arrayOf("audio/*", "application/octet-stream")) },
                    onOfferDownload = { prepareDownload(it) }, onSignIn = { when { it == "audible" -> audibleMarketOpen = true; it in app.nativeSourceUi -> { detail = null; profilePage = "source:$it"; tab = 2 }; else -> passwordSource = sources.firstOrNull { source -> source.id == it } } },
                    onRefreshAudible = { refreshAudibleLibrary() }, onOpenBook = { catalogDetail = it }, onTaste = { candidate, verdict -> task { app.discovery.rate(candidate, verdict) } },
                    onBrowseTarget = { discoveryTarget = it; detail = null; tab = 1 }, onSimilar = { discoverySeed = it; detail = null; tab = 1 }, onRemoveBook = { task {
                    removeLibraryBook(book); detail = null; message("Removed from library. Audio files kept.")
                } }, onPlay = { playback.play(book); detail = null; playerOpen = true }, onFinish = { task { setFinished(book, !book.finished) } },
                    onFollow = { follow -> task {
                        val key = discoveryFollows(listOf(follow)).firstOrNull()?.key
                        val matches = follows.filter { discoveryFollows(listOf(it)).firstOrNull()?.key == key }
                        if (matches.isNotEmpty()) matches.forEach { app.library.dao.unfollow(it) } else app.library.dao.follow(follow)
                    } },
                    onRemove = { deleteDownloadedAudio(book) },
                    onUnlink = { task { if (player.bookId == book.id) playback.stop(); app.library.forgetImportedLinks(book); message("Files unlinked. Originals and listening history kept.") } },
                    onDownload = {
                        if (book.sourceId == "no.deichman.libby" && app.sources.supportsLibbyLibrarySelection() && book.sourceBookId != null) prepareDownload(book.discoveryBook())
                        else if (book.sourceId in setOf("audible", AudibleSource.LIBRARY_SOURCE_ID) && book.sourceBookId != null) prepareDownload(book.discoveryBook())
                        else if (app.nativeSources[book.sourceId]?.let { it.downloads != null || it.offlineDownloads != null } == true) task {
                            val native = app.nativeSources[book.sourceId]!!
                            native.downloads?.enqueue(book, app.transfers)
                                ?: native.offlineDownloads!!.enqueue(book, app.transfers)
                            showDownloads()
                        }
                        else {
                            if (book.sourceId != null && book.sourceBookId != null) {
                                // Re-resolve through the current provider. Never fall back to a saved locator.
                                prepareDownload(CatalogBook(book.sourceId, book.sourceBookId, book.title, book.author,
                                    book.description, book.coverUrl, book.series, durationMs = book.durationMs))
                            } else sourceNotice = "This saved download needs a verified source. Find this edition in Sources and try again."

                        }
                    })
            }
            }
        }
        catalogDetail?.let { group ->
            CompositionLocalProvider(LocalDetailSnackbar provides snackbar, LocalDetailDownloads provides DetailDownloadActions(preparingDownloads, ::showDownloads, { book, enhanced -> prepareDownload(book, enhanced) },
                importAudio = { detail = null; catalogDetail = null; importAudioOpen = true },
                chooseDownloadFolder = { folderPicker.launch(app.preferences.destination) },
                onPlayBook = { playback.play(it); detail = null; catalogDetail = null; playerOpen = true })) {
            DiscoverDetail(app, group, discoverySources, books, follows, onDismiss = { catalogDetail = null },
                onSave = { result -> task { saveCatalog(result) } },
                onFollow = { author -> task { app.library.dao.follow(Follow("author", author)) } },
                onDownload = { prepareDownload(it) }, onSignIn = { when { it == "audible" -> audibleMarketOpen = true; it in app.nativeSourceUi -> { catalogDetail = null; profilePage = "source:$it"; tab = 2 }; else -> passwordSource = sources.firstOrNull { source -> source.id == it } } },
                onPlay = { playback.play(it); catalogDetail = null; playerOpen = true }, onCheckAudibleLibrary = { refreshAudibleLibrary() },
                taste = taste, onTaste = { candidate, verdict -> task { app.discovery.rate(candidate, verdict) } },
                onFollowSeries = { series -> task { app.library.dao.follow(Follow("series", discoverySeries(series) ?: series)) } },
                onBrowseTarget = { discoveryTarget = it; catalogDetail = null; tab = 1 }, onSimilar = { discoverySeed = it; catalogDetail = null; tab = 1 })
            }
        }
        pendingLibraryFileDeletion?.let { selected ->
            val selectedIds = selected.map { it.id }.toSet()
            key(selectedIds) { LibraryFileDeletionFlow(app, selectedIds,
                onBeforeDelete = { ids ->
                    val current = ids.mapNotNull { app.library.dao.book(it) }
                    val related = app.transfers.jobs.value.filter { job -> current.any { book ->
                        job.id == book.acquisitionId || job.source == book.acquisitionUri && job.title == book.title
                    } }.map { it.id }.toSet()
                    related.forEach(app.transfers::cancel)
                    check(withTimeoutOrNull(30_000) { app.transfers.jobs.first { jobs -> jobs.none { it.id in related && it.state !in TransferStates.terminal } } } != null) {
                        "A download is still finishing. Try again shortly."
                    }
                    if (player.bookId in ids) playback.stop()
                }, onAfterDelete = { outcome ->
                    val deletedDownloads = outcome.items.filter {
                        it.status in setOf(AudioFileDeleteStatus.Deleted, AudioFileDeleteStatus.Missing) && (it.file.managed || it.file.offlinePackage)
                    }.flatMap { it.file.bookIds }.toSet()
                    val current = deletedDownloads.mapNotNull { app.library.dao.book(it) }
                    app.transfers.jobs.value.filter { job -> current.any { book ->
                        job.id == book.acquisitionId || job.source == book.acquisitionUri && job.title == book.title
                    } }.forEach { app.transfers.dismiss(it.id) }
                }, onDismiss = { pendingLibraryFileDeletion = null }) }
        }
        if (!launchHandled) Surface(Modifier.fillMaxSize(), color = Paper) {}
        if (launchHandled) PlayerSheet(playerOpen, onClose = { playerOpen = false },
            state = playerSheetState, miniBounds = miniCoverBounds, miniContainerBounds = miniPlayerBounds,
            bottomNavigation = { bottomNavigation(Modifier) }, artworkTint = playerArtworkTint,
            artworkGradientEnabled = settings.playerArtworkGradient,
            compactContent = {
                MiniPlayer(player, playerBook, { if (playerOpen) frozenMiniPosition else position.value }, onClick = {}, onToggle = {},
                    hideCover = true)
            }) { motion, dragHandle ->
            PlayerPanel(app, playback, player, playerBook, settings.sleepMinutes,
                onClose = { playerOpen = false }, onMessage = ::message,
                sheetMotion = motion, dragHandle = dragHandle, onChangeCover = changeCoverArt,
                onOpenBookDetails = { book ->
                    returnToPlayerFrom = book.id
                    playerOpen = false
                    detail = book
                })
        }

      }
      }
      }
    }
}

@Composable internal fun Heading(title: String, subtitle: String, action: @Composable (() -> Unit)? = null) {
    Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), fontFamily = FontFamily.Serif, fontSize = 32.sp, lineHeight = 38.sp)
            action?.invoke()
        }
        Spacer(Modifier.height(6.dp)); Text(subtitle, color = Muted, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable internal fun EmptyShelf(title: String, text: String, action: String, onAction: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.height(100.dp).padding(bottom = 20.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(Blue to 68, Muted to 82, Brass to 58, Ink to 74).forEach { (color, height) -> Box(Modifier.width(22.dp).height(height.dp).clip(RoundedCornerShape(3.dp)).background(color)) }
        }
        Text(title, fontFamily = FontFamily.Serif, fontSize = 25.sp)
        Text(text, Modifier.padding(top = 12.dp, bottom = 24.dp), color = Muted, style = MaterialTheme.typography.bodyMedium)
        Button(onClick = onAction, contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)) { Text(action) }
    }
}

@Composable internal fun Cover(title: String, url: String?, modifier: Modifier = Modifier, elevated: Boolean = false) {
    val colors = listOf(Color(0xFF8B4F2C), Color(0xFF6B6147), Color(0xFF795342), Color(0xFF8A692F))
    val shape = RoundedCornerShape(if (elevated) 10.dp else 5.dp)
    Box((if (elevated) modifier.shadow(12.dp, shape) else modifier).clip(shape).background(colors[(title.hashCode() and Int.MAX_VALUE) % colors.size])) {
        Box(Modifier.fillMaxHeight().width(4.dp).background(Color.Black.copy(alpha = .18f)))
        Text(title, Modifier.padding(10.dp).align(Alignment.Center), color = Color.White, fontFamily = FontFamily.Serif, fontSize = if (elevated) 18.sp else 13.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
        if (!url.isNullOrBlank()) AsyncImage(model = url, contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
    }
}

/** A flat row on the page: the cover is the visual, so there is no card around it. */
@Composable internal fun BookRow(title: String, author: String, cover: String?, status: String, meta: String = "", release: String? = null, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, trailing: @Composable (() -> Unit)? = null) {
    Surface(modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Book options"), color = Color.Transparent) {
        Row(Modifier.heightIn(min = 96.dp).padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            NaturalCover(title, cover, Modifier.widthIn(max = 60.dp), maxHeight = 80.dp)
            Column(Modifier.weight(1f)) {
                Text(title, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(author, Modifier.padding(top = 2.dp), color = Muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (meta.isNotBlank()) Text(meta, Modifier.padding(top = 2.dp), color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(joinMeta(release, status), Modifier.padding(top = 6.dp), color = Blue, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            trailing?.invoke()
        }
    }
}

/** Label/value pairs. Library details say "Unknown"; catalog details leave missing facts out. */
@Composable internal fun Facts(facts: List<Pair<String, String?>>, showUnknown: Boolean) {
    val shown = facts.filter { showUnknown || it.second != null }
    if (shown.isEmpty()) return
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        shown.forEach { (label, value) -> Column {
            Text(label, color = Muted, fontSize = 12.sp)
            Text(value ?: "Unknown", color = if (value == null) Muted else MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
        } }
    }
}

@Composable private fun DownloadDialog(initialTitle: String, initialSource: String, initialKind: TransferKind, hasFolder: Boolean, torBoxConnected: Boolean, onDismiss: () -> Unit, onStart: (String, String, TransferKind) -> Unit) {
    var title by remember { mutableStateOf(initialTitle) }; var source by remember { mutableStateOf(initialSource) }; var kind by remember { mutableStateOf(initialKind) }
    val keyboard = LocalSoftwareKeyboardController.current
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.ui_new_download_d1dd2a)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(title, { title = it }, label = { Text(stringResource(R.string.ui_book_title_optional_7631bc)) }, singleLine = true)
            if (initialKind == TransferKind.AAXC) {
                Text(stringResource(R.string.ui_download_from_your_audible_library_the_app_pr_ad2791))
            } else {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) { TransferKind.entries.filter { it != TransferKind.UPLOAD && it != TransferKind.AAXC && it != TransferKind.HTTP_SET && it != TransferKind.LIBBY && it != TransferKind.OFFLINE_DRM && it != TransferKind.SOULSEEK && (it != TransferKind.TORBOX || torBoxConnected) }.forEach { value -> FilterChip(selected = kind == value, onClick = { kind = value }, label = { Text(value.name) }) } }
                OutlinedTextField(source, { source = it }, label = { Text(if (kind in setOf(TransferKind.TORRENT, TransferKind.TORBOX)) "Magnet link" else "Audio or stream URL") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }), maxLines = 4)
            }
            if (kind == TransferKind.TORBOX) Text(stringResource(R.string.ui_torbox_fetches_the_torrent_using_your_account_9cf6c2), color = Muted, fontSize = 12.sp)
            if (!hasFolder) Text(stringResource(R.string.ui_choose_your_audio_folder_on_the_next_step_it__f668ff), color = Muted, fontSize = 12.sp)
            if (kind == TransferKind.HLS || kind == TransferKind.DASH) Text(stringResource(R.string.ui_streaming_downloads_may_use_an_offline_packag_fef2e0), color = Muted, fontSize = 12.sp)
        }
    }, confirmButton = { TextButton(onClick = { onStart(title.trim().ifBlank { suggestedDownloadTitle(source) }, source.trim(), kind) }, enabled = source.isNotBlank()) { Text(stringResource(R.string.ui_download_d6eafe)) } }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_cancel_19766e)) } })
}

@Composable internal fun SavedPlaybackActions(book: Book, streamUi: NativeSourceUi?, onPlay: () -> Unit, onDownload: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        streamUi?.streamHeading?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
        Button(onClick = onPlay, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Icon(Icons.Rounded.PlayArrow, null)
            Spacer(Modifier.width(8.dp))
            Text(when {
                streamUi != null -> "Stream"
                book.finished -> "Listen again"
                book.positionMs > 0 || book.trackIndex > 0 -> "Continue listening"
                else -> "Play"
            })
        }
        streamUi?.CompactBookActions(book, onDownload)
    }
}

@Composable internal fun BookDetail(app: AudiobookApp, book: Book, registeredSources: List<SourceInfo>, saved: List<Book>, follows: List<Follow>, taste: List<Taste>, onTaste: (CatalogBook, String?) -> Unit, onBrowseTarget: (DiscoveryTarget) -> Unit, onSimilar: (CatalogBook) -> Unit, onPlay: () -> Unit, onFinish: () -> Unit, onFollow: (Follow) -> Unit, onRemove: () -> Unit, onUnlink: () -> Unit, onRemoveBook: () -> Unit, onDownload: () -> Unit,
    onSave: () -> Unit, onManageLists: () -> Unit, onRelink: () -> Unit, onOfferDownload: (CatalogBook) -> Unit, onSignIn: (String) -> Unit,
    onRefreshAudible: () -> Unit, onOpenBook: (CatalogGroup) -> Unit, onSeriesPlay: (Book) -> Unit) {
    val sourceSelection by app.sources.discoverySelection.collectAsStateWithLifecycle()
    val sources = registeredSources.filter { sourceEnabled(sourceSelection, it.id) }
    var ratingMetadata by remember(book.id) { mutableStateOf(book.discoveryBook()) }
    var exactOffers by remember(book.id) { mutableStateOf(emptyList<CatalogBook>()) }
    var related by remember { mutableStateOf<DiscoveryTarget?>(null) }
    val browse: (DiscoveryTarget) -> Unit = { related = it }
    related?.let { RelatedBooksSheet(app, it, onDismiss = { related = null }, onOpenBook = onOpenBook, onPlay = onSeriesPlay) }
    var removeConfirm by remember { mutableStateOf(false) }
    var optionsOpen by remember { mutableStateOf(false) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        val preferredOrder by app.sourceOrder.state.collectAsStateWithLifecycle()
        BookDetailHeader(book.discoveryBook(), browse, sample = {
            if (!book.hasAudio) BookDetailPreview(ratingMetadata, exactOffers, sources, preferredOrder)
        })
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BookDetailFacts(listOf("Length" to formatLength(lengthOf(book)), releaseDateLabel(book.releaseDate) to formatReleaseDate(book.releaseDate)), ratingMetadata)
        }
        val promotedNativeUis = mutableListOf<NativeSourceUi>()
        key(book.id) {
            for (nativeUi in app.nativeSourceUi.values) {
                if (key(nativeUi.sourceId) { nativeUi.rememberCanPromoteBookDownload(book) }) {
                    promotedNativeUis.add(nativeUi)
                }
            }
        }
        val streamUi = promotedNativeUis.firstOrNull { it.streamHeading != null && book.isInCloud }
        if (streamUi == null && (book.hasAudio || book.sourceId !in setOf("audible", AudibleSource.LIBRARY_SOURCE_ID)))
            formatBytes(sizeOf(book))?.let { Facts(listOf("Size" to it), showUnknown = false) }
        if (book.finished) {
            Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                FinishedDisclosure(onMarkUnfinished = onFinish)
                Spacer(Modifier.width(12.dp))
                BookTasteActions(book.discoveryBook(), taste, onTaste)
            }
        }
        val directDownloadPromoted = !book.hasAudio &&
            sources.any { detailSourceContains(it.id, book.sourceId.orEmpty()) } &&
            book.acquisitionUri != null &&
            book.sourceId !in setOf("audible", AudibleSource.LIBRARY_SOURCE_ID) &&
            app.nativeSourceUi[book.sourceId]?.hasCatalogActions(book.discoveryBook()) != true
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (book.hasAudio) Column(Modifier.fillMaxWidth()) {
                SavedPlaybackActions(book, streamUi, onPlay, onDownload)
                if (book.finished) FinishedBookArchiveAction(app.audiobookshelf, book)
                EnjoyedBookInsight(app, ratingMetadata, book, taste, exactOffers,
                    modifier = Modifier.padding(top = BookDetailSpacing.playbackToEnjoyedInsight))
            }
            else if (sources.any { detailSourceContains(it.id, book.sourceId.orEmpty()) } && book.sourceId in setOf("audible", AudibleSource.LIBRARY_SOURCE_ID) && book.sourceBookId != null) {
                Column(Modifier.padding(top = 24.dp)) { AudibleBookDownloadAction(app, book.discoveryBook(), onDownload) }
            }
            else if (directDownloadPromoted) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DetailDownloadHeading(sourceLabel(sources, book.sourceId.orEmpty()))
                Button(onClick = onDownload, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Icon(Icons.Rounded.Download, null); Spacer(Modifier.width(8.dp)); Text("Download audio") }
            }
            if (!book.hasAudio) EnjoyedBookInsight(app, ratingMetadata, book, taste, exactOffers)
            if (book.tracks.any { it.uri.startsWith("missing:") }) OutlinedButton(onClick = onRelink) {
                Icon(Icons.Rounded.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text("Locate missing audio")
            }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        key(book.id) { promotedNativeUis.filterNot { it === streamUi }.forEach { key(it.sourceId) { it.CompactBookActions(book, onDownload) } } }
                    }
                    if (book.tracks.any { it.managed || it.offlinePackage }) TextButton(onClick = { removeConfirm = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.DeleteOutline, "Delete downloaded files", Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Delete files")
                    }
                }
                // Use the trailing page inset for half of the overflow target. Its dots
                // align with the content edge while the saved status gets the freed width.
                Row(Modifier.fillMaxWidth().layout { measurable, constraints ->
                    val trailingInset = 24.dp.roundToPx()
                    val row = measurable.measure(constraints.copy(
                        minWidth = constraints.minWidth + trailingInset,
                        maxWidth = constraints.maxWidth + trailingInset,
                    ))
                    layout(constraints.maxWidth, row.height) { row.placeRelative(0, 0) }
                }, verticalAlignment = Alignment.CenterVertically) {
                    DetailLibraryButton(saved = !book.isReadStatusOnly, onAdd = onSave, modifier = Modifier.weight(1f))
                    Box {
                        IconButton(onClick = { optionsOpen = true }, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.MoreVert, "More book actions") }
                        DropdownMenu(expanded = optionsOpen, onDismissRequest = { optionsOpen = false }) {
                            app.nativeSourceUi.values.forEach { it.BookMenuItems(book, onDownload) { optionsOpen = false } }
                            DropdownMenuItem(text = { Text("Manage lists") }, leadingIcon = { Icon(Icons.Rounded.CollectionsBookmark, null) }, onClick = { optionsOpen = false; onManageLists() })
                            DropdownMenuItem(text = { Text(if (book.finished) "Mark as not finished" else "Mark as finished") }, leadingIcon = { Icon(if (book.finished) Icons.Rounded.RadioButtonUnchecked else Icons.Rounded.CheckCircleOutline, null) }, onClick = { optionsOpen = false; onFinish() })
                            if (book.tracks.any { !it.managed }) DropdownMenuItem(text = { Text(stringResource(R.string.ui_unlink_imported_files_keep_originals_5fc59c)) }, onClick = { optionsOpen = false; onUnlink() })
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text(stringResource(R.string.ui_remove_from_library_8e7161)) }, leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null) }, onClick = { optionsOpen = false; onRemoveBook() })
                        }
                    }
                }
            }
        }
        BookSourcesAndNext(app, groupCatalog(listOf(book.discoveryBook())).first(), sources, saved, targetBook = book,
            onDownload = onOfferDownload, onSignIn = onSignIn, onCheckAudibleLibrary = { onRefreshAudible() }, onBrowseTarget = browse,
            primaryAudibleAsin = book.sourceBookId.takeIf { !book.hasAudio && book.sourceId in setOf("audible", AudibleSource.LIBRARY_SOURCE_ID) },
            primaryDownloadKey = detailDownloadKey(book.discoveryBook()).takeIf { directDownloadPromoted || promotedNativeUis.isNotEmpty() },
            onOpenBook = onOpenBook, onMetadata = { ratingMetadata = it }, onOffers = { exactOffers = it }, relatedActions = { SimilarBooksAction(book.discoveryBook(), onSimilar) }, personalActions = {
                if (!book.finished) DiscoveryBookActions(book.discoveryBook(), taste, onTaste)
            })
        if (book.tracks.any { AudibleEncryptedPlayback.owns(it.uri) }) {
            Text("Converting to M4B in the background. You can listen now.", color = Muted, fontSize = 12.sp)
        } else if (book.tracks.any { it.offlinePackage }) Text(stringResource(R.string.ui_offline_stream_package_stored_inside_the_app__82901d), color = Muted, fontSize = 12.sp)
        else if (book.hasAudio) Text("${book.tracks.size} audio file${if (book.tracks.size == 1) "" else "s"} linked", color = Muted, fontSize = 12.sp)
        Spacer(Modifier.height(24.dp))
    }
    if (removeConfirm) AlertDialog(onDismissRequest = { removeConfirm = false }, title = { Text(stringResource(R.string.ui_remove_downloaded_audio_21b447)) }, text = { Text(stringResource(R.string.ui_the_app_s_downloaded_files_for_this_book_will_e1294e)) },
        confirmButton = { TextButton(onClick = { removeConfirm = false; onRemove() }) { Text(stringResource(R.string.ui_remove_audio_4a4c9e)) } }, dismissButton = { TextButton(onClick = { removeConfirm = false }) { Text(stringResource(R.string.ui_keep_files_fad325)) } })
}

@Composable internal fun SettingsPanel(settings: ListeningSettings, section: String = "Appearance & storage", torBoxConnected: Boolean, onTorBoxConnect: () -> Unit, onTorBoxDisconnect: () -> Unit, onUpdate: (ListeningSettings) -> Unit, onFolder: () -> Unit, onScan: () -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (section == "Appearance & storage") {
        Text(stringResource(R.string.ui_appearance_3907fa), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            ThemeMode.entries.forEachIndexed { i, mode -> SegmentedButton(selected = settings.theme == mode, onClick = { onUpdate(settings.copy(theme = mode)) }, shape = SegmentedButtonDefaults.itemShape(i, ThemeMode.entries.size)) { Text(mode.label) } }
        }
        ToggleRow("Display book name and author in player", "Show the book name and author below the cover.", !settings.hideNowPlayingMetadata) {
            onUpdate(settings.copy(hideNowPlayingMetadata = !it))
        }
        ToggleRow("Use cover colors in player", "Blend the book cover's colors into the player background.", settings.playerArtworkGradient) {
            onUpdate(settings.copy(playerArtworkGradient = it))
        }
        ToggleRow("Library suggestions", "Tap the sparkle in Library to find your next listen or build a list.", settings.librarySuggestions) {
            onUpdate(settings.copy(librarySuggestions = it))
        }
        if (settings.librarySuggestions) LibrarySuggestionsModelStatus()
        if (DistributionChannel.supportsInAppUpdates) ToggleRow("Show app updates", "Show new releases at the top of Profile.", settings.showUpdateNotice) {
            onUpdate(settings.copy(showUpdateNotice = it))
        }
        val settingsContext = LocalContext.current
        val frogStore = remember(settingsContext) { FrogAvatarStore(settingsContext) }
        val activityRepository = remember(settingsContext) { ListeningActivityRepository.get(settingsContext) }
        val frogAvatar = rememberFrogAvatar(frogStore)
        FrogProfileRow(frogAvatar, frogStore, activityRepository)
        HorizontalDivider(Modifier.padding(top = 8.dp))
        Text(stringResource(R.string.ui_audio_folder_269e40), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
        OutlinedButton(onClick = onFolder, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Rounded.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text(settings.folderName, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        TextButton(onClick = onScan, enabled = settings.folder != null) { Text(stringResource(R.string.ui_import_books_from_this_folder_d04a31)) }
        HorizontalDivider()
        }
        if (section == "Downloads") {
        DownloadNetworkSettings()
        if (DistributionChannel.allowsAudibleDecrypt) {
            HorizontalDivider()
            NativeAudibleSettings()
        }
        HorizontalDivider()
        Text(stringResource(R.string.ui_torrent_downloads_671324), fontWeight = FontWeight.SemiBold)
        Text(stringResource(R.string.ui_download_on_this_phone_or_let_your_torbox_acc_5a6ab6), color = Muted, style = MaterialTheme.typography.bodySmall)
        if (torBoxConnected) {
            ToggleRow("Use TorBox", "Applies to new torrent downloads. Existing jobs keep their downloader.", settings.useTorBox) { onUpdate(settings.copy(useTorBox = it)) }
            TextButton(onClick = onTorBoxDisconnect) { Text(stringResource(R.string.ui_disconnect_torbox_c9429a)) }
        } else {
            OutlinedButton(onClick = onTorBoxConnect, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ui_connect_torbox_8df1d9)) }
        }
        HorizontalDivider()
        }
        if (section == "Playback") {
        PlaybackPreferences(settings, onUpdate)
        }
        Text("Version ${app.mybooks.BuildConfig.VERSION_NAME} • Library stored on this phone", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 16.dp))
    }
}

@Composable internal fun ToggleRow(title: String, text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f)) { Text(title, fontWeight = FontWeight.Medium); Text(text, color = Muted, fontSize = 12.sp, lineHeight = 18.sp) }
        Switch(checked, onChange, Modifier.semantics { contentDescription = title })
    }
}

private fun size(bytes: Long): String = when { bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024)); bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024)); bytes >= 1024 -> "%.1f KB".format(bytes / 1024.0); else -> "$bytes bytes" }


private fun CatalogBook.libraryBook() = Book(title = title, author = author, description = description, coverUrl = app.mybooks.sources.ProviderLinks.cover(coverUrl),
    sourceId = sourceId, sourceBookId = id, series = series,
    durationMs = durationMs, sizeBytes = sizeBytes, releaseDate = releaseDate, narrator = narrator)

/** A refreshed library row carries the provider's purchase instant so a new purchase ranks first in "Newest added". */
private fun CatalogBook.sourceLibraryBook() = SourceLibraryBook(libraryBook(), purchasedAt)

private fun CatalogBook.relatedSourceIds(): Set<String> =
    if (sourceId in setOf("audible", AudibleSource.LIBRARY_SOURCE_ID)) setOf("audible", AudibleSource.LIBRARY_SOURCE_ID) else setOf(sourceId)

internal fun Book.workKey() = catalogWorkKey(CatalogBook(sourceId.orEmpty(), sourceBookId ?: id, title, author))

private fun Book.catalogCandidate() = CatalogBook(sourceId.orEmpty(), sourceBookId ?: id, title, author, description, coverUrl, series,
    durationMs = durationMs, sizeBytes = sizeBytes, releaseDate = releaseDate, narrator = narrator)

internal fun libbyTitleScope(book: CatalogBook): Pair<String, String>? {
    val parts = book.id.split(':')
    val key = if (parts.size == 1) "deichman" else if (parts.size == 2) parts[0] else return null
    val id = parts.last()
    return if (app.mybooks.sources.libby.LibbyLibrary.KEY.matches(key) && id.matches(Regex("[0-9]+"))) key to id else null
}

internal fun libbyLoanMatches(book: CatalogBook, loan: LibbyLoan): Boolean {
    if (book.sourceId != "no.deichman.libby") return false
    val parts = book.id.split(':')
    if (parts.size == 3 && parts[0] == "loan") return parts[1] == loan.cardId && parts[2] == loan.id
    val scope = libbyTitleScope(book) ?: return false
    return libbyLibraryMatches(scope.first, loan.libraryKey, loan.libraryKeys) && scope.second == loan.id
}

internal fun libbyOfficialUrl(book: CatalogBook?, selectedLibrary: String): String = book?.let(::libbyTitleScope)?.let { (key, id) ->
    "https://libbyapp.com/library/$key/everything/page-1/$id"
} ?: "https://libbyapp.com/library/$selectedLibrary"

private data class SourceInstallRequest(val json: String, val permissions: SourcePermissions, val origin: String, val replaces: InstalledSummary?)

/** Collects the live job list in its own recompose scope, so 400 ms progress ticks never recompose the caller. */
@Composable
private fun TransferJobsHost(jobs: kotlinx.coroutines.flow.StateFlow<List<app.mybooks.downloads.TransferJob>>, content: @Composable (List<app.mybooks.downloads.TransferJob>) -> Unit) {
    val list by jobs.collectAsStateWithLifecycle()
    content(list)
}
