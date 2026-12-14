package app.mybooks.sources.hoopla

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.LocalLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.R
import app.mybooks.data.Book
import app.mybooks.data.hasAudio
import app.mybooks.downloads.TransferJob
import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.TransferStates
import app.mybooks.sources.CatalogBook
import app.mybooks.ui.Cover
import app.mybooks.ui.DownloadProgressIndicator
import app.mybooks.ui.LocalCompactSourceCard
import app.mybooks.ui.LocalDetailDownloads
import app.mybooks.ui.LocalSourceCardPrice
import app.mybooks.ui.SourceOfferActionLabel
import app.mybooks.ui.SourceCardFooter
import app.mybooks.ui.SourceLogo
import app.mybooks.ui.SourceNavigationRow
import app.mybooks.ui.SourceSetupStep
import app.mybooks.ui.sources.NativeSourceUi
import app.mybooks.ui.sources.SourceCardPresentation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Injectable account & borrow actions support deterministic UI fixtures without real credentials. */
internal interface HooplaAccountUi {
    fun isSignedIn(): Boolean
    fun sessionKey(): Long = if (isSignedIn()) 1L else 0L
    fun session(): HooplaAccountSession? = null
    suspend fun signIn(email: String, password: String): HooplaAccountSession
    suspend fun selectPatron(patronId: String): HooplaAccountSession
    suspend fun syncBorrowed(refresh: Boolean = false): HooplaLibraryRepository.HooplaBorrowSnapshot
    suspend fun importCatalog(book: CatalogBook): Book
    suspend fun borrow(book: CatalogBook, target: Book? = null): Book
    suspend fun acquireOffline(book: CatalogBook, target: Book? = null): String
    fun hasOfflineDownload(titleId: String): Boolean = false
    suspend fun renew(titleId: String): HooplaBorrowedBook?
    suspend fun returnTitle(titleId: String)
    suspend fun titleDetail(titleId: String): HooplaTitle
    fun disconnect()
}

private enum class HooplaCheckStatus {
    CHECKING,
    READY,
    ERROR,
}

internal class HooplaNativeUi(
    private val context: Context,
    private val repository: HooplaLibraryRepository,
    private val account: HooplaAccount = HooplaAccount.get(context),
    private val testAccount: HooplaAccountUi? = null,
) : NativeSourceUi {

    override val sourceId = HooplaSource.ID
    override val title = HooplaSource.NAME

    private val menuScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val accountAdapter: HooplaAccountUi by lazy {
        testAccount ?: object : HooplaAccountUi {
            override fun isSignedIn() = repository.isSignedIn()
            override fun sessionKey() = repository.sessionGeneration()
            override fun session() = repository.session()
            override suspend fun signIn(email: String, password: String) = repository.signIn(email, password)
            override suspend fun selectPatron(patronId: String) = repository.selectPatron(patronId)
            override suspend fun syncBorrowed(refresh: Boolean) = repository.syncBorrowed(refresh)
            override suspend fun importCatalog(book: CatalogBook) = repository.importCatalog(book)
            override suspend fun borrow(book: CatalogBook, target: Book?) = repository.borrowAndPrepare(book, target)
            override suspend fun acquireOffline(book: CatalogBook, target: Book?) = repository.acquireOffline(book, target)
            override fun hasOfflineDownload(titleId: String) = repository.hasOfflineDownload(titleId)
            override suspend fun renew(titleId: String) = repository.renew(titleId)
            override suspend fun returnTitle(titleId: String) = repository.returnTitle(titleId)
            override suspend fun titleDetail(titleId: String) = repository.titleDetail(titleId)
            override fun disconnect() = repository.disconnect()
        }
    }

    @Composable
    override fun card(): SourceCardPresentation = SourceCardPresentation(
        icon = Icons.Rounded.LocalLibrary,
        description = HooplaSource.DESCRIPTION,
        kind = "Library",
        status = if (accountAdapter.isSignedIn()) "Connected" else null,
        managementLabel = "Manage Hoopla",
    )

    override fun hasCatalogActions(book: CatalogBook): Boolean = book.sourceId == sourceId

    @Composable
    private fun rememberIsHooplaBorrowedOrDownloading(titleId: String): Boolean {
        val signedIn = accountAdapter.isSignedIn()
        if (!signedIn) return false
        val borrowSnapshot by repository.borrowState.collectAsStateWithLifecycle()
        val downloadJobs by repository.downloadJobs.collectAsStateWithLifecycle()
        val sessionKey = accountAdapter.sessionKey()
        var syncedBorrow by remember(titleId, sessionKey) { mutableStateOf<HooplaBorrowedBook?>(null) }
        val activeBorrow = borrowSnapshot.borrowed.firstOrNull { it.id == titleId } ?: syncedBorrow
        LaunchedEffect(borrowSnapshot.borrowed) {
            if (testAccount == null && borrowSnapshot.signedIn && borrowSnapshot.borrowed.none { it.id == titleId }) {
                syncedBorrow = null
            }
        }
        LaunchedEffect(titleId, signedIn, sessionKey) {
            if (activeBorrow == null) {
                syncedBorrow = try {
                    accountAdapter.syncBorrowed(refresh = false).borrowed.firstOrNull { it.id == titleId }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
        }
        val offlineJob = activeOfflineJob(downloadJobs, titleId)
        return activeBorrow != null || offlineJob != null
    }

    @Composable
    override fun rememberCanPromoteCatalogDownload(book: CatalogBook, targetBook: Book?): Boolean {
        if (book.sourceId != sourceId || !HooplaIds.isValidTitleId(book.id)) return false
        if (targetBook?.hasAudio == true) return false
        return rememberIsHooplaBorrowedOrDownloading(book.id)
    }

    @Composable
    override fun CatalogActions(book: CatalogBook) {
        CatalogAcquisition(book, targetBook = null)
    }

    @Composable
    override fun CatalogAcquisition(book: CatalogBook, targetBook: Book?) {
        if (book.sourceId != sourceId || !HooplaIds.isValidTitleId(book.id)) return
        val uriHandler = LocalUriHandler.current
        val scope = rememberCoroutineScope()
        val downloadActions = LocalDetailDownloads.current
        val borrowSnapshot by repository.borrowState.collectAsStateWithLifecycle()
        val localBooks by repository.libraryBooks.collectAsStateWithLifecycle(initialValue = emptyList())
        val downloadJobs by repository.downloadJobs.collectAsStateWithLifecycle()
        val signedIn = accountAdapter.isSignedIn()
        val sessionKey = accountAdapter.sessionKey()
        var syncedBorrow by remember(book.id, sessionKey) { mutableStateOf<HooplaBorrowedBook?>(null) }
        val activeBorrow = borrowSnapshot.borrowed.firstOrNull { it.id == book.id } ?: syncedBorrow

        var retryCount by remember(book.id) { mutableIntStateOf(0) }
        var detail by remember(book.id, sessionKey) { mutableStateOf<HooplaTitle?>(null) }
        var checkStatus by remember(book.id, sessionKey) {
            mutableStateOf(if (signedIn && activeBorrow == null) HooplaCheckStatus.CHECKING else HooplaCheckStatus.READY)
        }
        var actionBusy by remember(book.id) { mutableStateOf(false) }
        var errorMessage by remember(book.id) { mutableStateOf<String?>(null) }
        var confirmReturn by remember(book.id) { mutableStateOf(false) }

        LaunchedEffect(borrowSnapshot.borrowed) {
            if (testAccount == null && borrowSnapshot.signedIn && borrowSnapshot.borrowed.none { it.id == book.id }) {
                syncedBorrow = null
                if (detail?.circulation != null) {
                    detail = detail?.copy(circulation = null)
                }
            }
        }

        LaunchedEffect(book.id, signedIn, sessionKey, retryCount) {
            if (!signedIn) {
                detail = null
                syncedBorrow = null
                checkStatus = HooplaCheckStatus.READY
                return@LaunchedEffect
            }
            if (activeBorrow == null) {
                checkStatus = HooplaCheckStatus.CHECKING
            }
            try {
                syncedBorrow = runCatching { accountAdapter.syncBorrowed(refresh = false) }
                    .getOrNull()?.borrowed?.firstOrNull { it.id == book.id }
                detail = accountAdapter.titleDetail(book.id)
                checkStatus = HooplaCheckStatus.READY
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                checkStatus = if (activeBorrow != null) HooplaCheckStatus.READY else HooplaCheckStatus.ERROR
            }
        }

        val currentBorrow = activeBorrow ?: detail?.toBorrowedBook()
        val matchingLocal = targetBook ?: localBooks.firstOrNull { it.sourceId == sourceId && it.sourceBookId == book.id }
        val downloadedOffline = signedIn && (
            matchingLocal?.tracks?.any { it.uri == HooplaPlayback.offlineUri(book.id) } == true ||
                accountAdapter.hasOfflineDownload(book.id)
            )
        val offlineJob = if (signedIn) activeOfflineJob(downloadJobs, book.id) else null
        val licenseType = detail?.licenseType ?: currentBorrow?.licenseType
        val borrowable = HooplaTitle.isBorrowableLicenseType(licenseType)
        val availabilityText = when {
            !signedIn -> "Library not connected"
            downloadedOffline -> currentBorrow?.circulation?.availabilityLabel()?.let { "Downloaded offline · $it" } ?: "Downloaded offline"
            currentBorrow != null -> currentBorrow.circulation.availabilityLabel()
            checkStatus == HooplaCheckStatus.CHECKING -> "Checking Hoopla…"
            checkStatus == HooplaCheckStatus.ERROR -> "Could not check Hoopla"
            borrowable -> HooplaTitle.licenseAvailabilityLabel(licenseType) ?: "Available to borrow"
            else -> "Not borrowable on this card"
        }

        fun offerToUse(): CatalogBook =
            detail?.toCatalogBook(authenticated = true)
                ?: currentBorrow?.toCatalogBook()
                ?: book

        fun openInHoopla() {
            errorMessage = null
            runCatching { uriHandler.openUri(HooplaSource.productUrl(book.id)) }
                .onFailure { errorMessage = "No browser could open Hoopla." }
        }

        fun playCurrentBorrow() {
            actionBusy = true
            errorMessage = null
            scope.launch {
                try {
                    val prepared = if (targetBook != null && targetBook.sourceId == sourceId && targetBook.hasAudio) {
                        targetBook
                    } else {
                        accountAdapter.importCatalog(offerToUse())
                    }
                    downloadActions.onPlayBook?.invoke(prepared)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    errorMessage = "Could not start Hoopla playback. Refresh and try again."
                } finally {
                    actionBusy = false
                }
            }
        }

        fun downloadForOffline() {
            actionBusy = true
            errorMessage = null
            scope.launch {
                try {
                    accountAdapter.acquireOffline(offerToUse(), targetBook)
                    downloadActions.openDownloads()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    errorMessage = "Could not queue offline Hoopla download. You can stream it while online."
                } finally {
                    actionBusy = false
                }
            }
        }

        fun borrowAndPlay() {
            actionBusy = true
            errorMessage = null
            scope.launch {
                try {
                    val prepared = accountAdapter.borrow(book, targetBook)
                    downloadActions.onPlayBook?.invoke(prepared)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    errorMessage = "Could not borrow this audiobook. Check your Hoopla borrows or open Hoopla."
                } finally {
                    actionBusy = false
                }
            }
        }

        if (LocalCompactSourceCard.current) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SourceCardFooter(LocalSourceCardPrice.current, availabilityText) {
                    when {
                        !signedIn -> {
                            TextButton(onClick = ::openInHoopla) {
                                Text("Open in Hoopla", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        downloadedOffline -> {
                            FilledTonalButton(enabled = !actionBusy, onClick = ::playCurrentBorrow) {
                                Text(if (actionBusy) "Starting…" else "Play")
                            }
                        }
                        offlineJob != null -> {
                            TextButton(onClick = downloadActions.openDownloads) {
                                Text("View download", style = MaterialTheme.typography.labelMedium)
                            }
                            FilledTonalButton(enabled = !actionBusy, onClick = ::playCurrentBorrow) {
                                Text(if (actionBusy) "Starting…" else "Stream now")
                            }
                        }
                        currentBorrow != null -> {
                            TextButton(enabled = !actionBusy, onClick = ::playCurrentBorrow) {
                                Text("Stream now", style = MaterialTheme.typography.labelMedium)
                            }
                            FilledTonalButton(enabled = !actionBusy, onClick = ::downloadForOffline) {
                                SourceOfferActionLabel("Download")
                            }
                        }
                        checkStatus == HooplaCheckStatus.CHECKING -> {
                            TextButton(enabled = false, onClick = {}) {
                                Text("Checking…", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        borrowable -> {
                            FilledTonalButton(enabled = !actionBusy, onClick = ::borrowAndPlay) {
                                if (actionBusy) {
                                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(if (actionBusy) "Borrowing…" else "Borrow & Play")
                            }
                        }
                        else -> {
                            TextButton(onClick = ::openInHoopla) {
                                Text("Open in Hoopla", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
                errorMessage?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
            return
        }

        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        !signedIn -> {
                            Text(
                                "Connect Hoopla in Sources → Hoopla to borrow, stream, or download audiobooks offline.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        downloadedOffline -> {
                            Text(
                                availabilityText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(
                                enabled = !actionBusy,
                                onClick = ::playCurrentBorrow,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                if (actionBusy) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(8.dp))
                                } else {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(if (actionBusy) "Preparing playback…" else "Play")
                            }
                            TextButton(
                                enabled = !actionBusy,
                                onClick = { confirmReturn = true },
                                contentPadding = PaddingValues(horizontal = 4.dp),
                            ) {
                                Text("Return loan")
                            }
                        }
                        offlineJob != null -> {
                            Text(
                                offlineJobStatusText(offlineJob),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (offlineJob.state in TransferStates.active) {
                                DownloadProgressIndicator(offlineJob.progress.takeIf { offlineJob.progressKnown })
                            }
                            OutlinedButton(
                                onClick = downloadActions.openDownloads,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Text("View download")
                            }
                            FilledTonalButton(
                                enabled = !actionBusy,
                                onClick = ::playCurrentBorrow,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (actionBusy) "Preparing stream…" else "Stream now")
                            }
                            TextButton(
                                enabled = !actionBusy,
                                onClick = { confirmReturn = true },
                                contentPadding = PaddingValues(horizontal = 4.dp),
                            ) {
                                Text("Return loan")
                            }
                        }
                        currentBorrow != null -> {
                            Text(
                                currentBorrow.circulation.availabilityLabel(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(
                                enabled = !actionBusy,
                                onClick = ::downloadForOffline,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                if (actionBusy) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(8.dp))
                                } else {
                                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(if (actionBusy) "Queuing…" else "Download for offline")
                            }
                            OutlinedButton(
                                enabled = !actionBusy,
                                onClick = ::playCurrentBorrow,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Stream now")
                            }
                            TextButton(
                                enabled = !actionBusy,
                                onClick = { confirmReturn = true },
                                contentPadding = PaddingValues(horizontal = 4.dp),
                            ) {
                                Text("Return loan")
                            }
                        }
                        checkStatus == HooplaCheckStatus.CHECKING -> {
                            Text(
                                "Checking your Hoopla library…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        borrowable -> {
                            Text(
                                HooplaTitle.licenseAvailabilityLabel(licenseType) ?: "Available to borrow",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(
                                enabled = !actionBusy,
                                onClick = ::borrowAndPlay,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                if (actionBusy) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(8.dp))
                                } else {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(if (actionBusy) "Borrowing…" else "Borrow & Play")
                            }
                        }
                        checkStatus == HooplaCheckStatus.ERROR -> {
                            Text(
                                "Could not check Hoopla access. Try refreshing or open Hoopla.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        else -> {
                            Text(
                                detail?.lendingMessage?.takeIf(String::isNotBlank)
                                    ?: "This audiobook is not currently borrowable on your Hoopla card.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (signedIn && currentBorrow == null && checkStatus != HooplaCheckStatus.CHECKING) {
                    IconButton(onClick = { errorMessage = null; retryCount++ }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh Hoopla availability")
                    }
                }
            }
            OutlinedButton(
                onClick = ::openInHoopla,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Open in Hoopla")
            }
            errorMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }

        if (confirmReturn) {
            ReturnLoanConfirmDialog(
                title = book.title,
                onConfirm = {
                    confirmReturn = false
                    actionBusy = true
                    errorMessage = null
                    scope.launch {
                        try {
                            accountAdapter.returnTitle(book.id)
                            syncedBorrow = null
                            detail = detail?.copy(circulation = null)
                            retryCount++
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            errorMessage = "Could not return this Hoopla loan. Try again or return in Hoopla."
                        } finally {
                            actionBusy = false
                        }
                    }
                },
                onDismiss = { confirmReturn = false },
            )
        }
    }

    override fun hasBookDownloadActions(book: Book): Boolean = book.sourceId == sourceId

    @Composable
    override fun rememberCanPromoteBookDownload(book: Book): Boolean {
        if (book.sourceId != sourceId) return false
        val titleId = book.sourceBookId?.takeIf { HooplaIds.isValidTitleId(it) } ?: return false
        val downloadedOffline = book.tracks.any { it.uri == HooplaPlayback.offlineUri(titleId) } ||
            (accountAdapter.isSignedIn() && accountAdapter.hasOfflineDownload(titleId))
        if (downloadedOffline) return false
        return rememberIsHooplaBorrowedOrDownloading(titleId)
    }

    @Composable
    override fun CompactBookActions(book: Book, onDownload: () -> Unit) {
        if (book.sourceId != sourceId) return
        val titleId = book.sourceBookId?.takeIf { HooplaIds.isValidTitleId(it) } ?: return
        val catalogBook = remember(book.id, titleId, book.title, book.author) {
            CatalogBook(
                sourceId = sourceId,
                id = titleId,
                title = book.title,
                author = book.author,
                coverUrl = book.coverUrl,
                series = book.series,
                durationMs = book.durationMs,
                releaseDate = book.releaseDate,
                narrator = book.narrator,
                sourceUrl = HooplaSource.productUrl(titleId),
            )
        }
        Column(Modifier.padding(top = 16.dp)) {
            CatalogAcquisition(catalogBook, targetBook = book)
        }
    }

    @Composable
    override fun BookMenuItems(book: Book, onDownload: () -> Unit, onDismiss: () -> Unit) {
        if (book.sourceId != sourceId) return
        val titleId = book.sourceBookId?.takeIf { HooplaIds.isValidTitleId(it) } ?: return
        val uriHandler = LocalUriHandler.current
        val downloadActions = LocalDetailDownloads.current
        val signedIn = accountAdapter.isSignedIn()

        if (signedIn && book.hasAudio) {
            downloadActions.onPlayBook?.let { onPlayBook ->
                DropdownMenuItem(
                    text = { Text("Play on Hoopla") },
                    leadingIcon = { Icon(Icons.Rounded.PlayArrow, contentDescription = null) },
                    onClick = {
                        onDismiss()
                        onPlayBook(book)
                    },
                )
            }
        }
        if (signedIn && book.hasAudio) {
            DropdownMenuItem(
                text = { Text("Return to Hoopla") },
                onClick = {
                    onDismiss()
                    menuScope.launch {
                        runCatching { accountAdapter.returnTitle(titleId) }
                    }
                },
            )
        }
        DropdownMenuItem(
            text = { Text("Open in Hoopla") },
            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null) },
            onClick = {
                onDismiss()
                runCatching { uriHandler.openUri(HooplaSource.productUrl(titleId)) }
            },
        )
    }

    @Composable
    override fun SearchFailure(query: String) {
        val uriHandler = LocalUriHandler.current
        var error by remember { mutableStateOf<String?>(null) }
        OutlinedButton(onClick = {
            runCatching { uriHandler.openUri(HooplaSource.searchUrl(query)) }
                .onFailure { error = "No browser could open Hoopla." }
        }) {
            Text("Search Hoopla in browser")
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }

    @Composable
    override fun Management(
        padding: PaddingValues,
        activeBookId: String?,
        onPlay: (Book) -> Unit,
        onDownload: (Book) -> Unit,
    ) {
        val uriHandler = LocalUriHandler.current
        val scope = rememberCoroutineScope()
        val downloadActions = LocalDetailDownloads.current
        val localBooks by repository.libraryBooks.collectAsStateWithLifecycle(initialValue = emptyList())
        val borrowSnapshot by repository.borrowState.collectAsStateWithLifecycle()
        val downloadJobs by repository.downloadJobs.collectAsStateWithLifecycle()

        var connected by remember { mutableStateOf(accountAdapter.isSignedIn()) }
        var session by remember { mutableStateOf(accountAdapter.session()) }
        var syncedSnapshot by remember { mutableStateOf<HooplaLibraryRepository.HooplaBorrowSnapshot?>(null) }
        var busy by remember { mutableStateOf(false) }
        var busyTitleId by remember { mutableStateOf<String?>(null) }
        var notice by remember { mutableStateOf<String?>(null) }
        var noticeIsError by remember { mutableStateOf(false) }
        var email by remember { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        var showHowItWorks by remember { mutableStateOf(false) }
        var patronMenuExpanded by remember { mutableStateOf(false) }
        var returningBook by remember { mutableStateOf<HooplaBorrowedBook?>(null) }

        val activeSnapshot = if (testAccount != null) syncedSnapshot ?: borrowSnapshot else borrowSnapshot

        fun sync(refresh: Boolean) {
            busy = true
            notice = null
            noticeIsError = false
            scope.launch {
                try {
                    syncedSnapshot = accountAdapter.syncBorrowed(refresh = refresh)
                    session = accountAdapter.session()
                    connected = accountAdapter.isSignedIn()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    connected = accountAdapter.isSignedIn()
                    notice = "Could not load your Hoopla loans. Refresh or reconnect your account."
                    noticeIsError = true
                } finally {
                    busy = false
                }
            }
        }

        LaunchedEffect(accountAdapter, connected) {
            if (connected) sync(refresh = true)
        }

        val libraryTypeface = remember { FontFamily(Font(R.font.fraunces_semibold, FontWeight.SemiBold)) }
        val activePatron = session?.activePatron

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 24.dp,
                top = padding.calculateTopPadding() + 12.dp,
                end = 24.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(20.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(10.dp)) {
                            SourceLogo(HooplaSource.ID, Modifier.padding(8.dp))
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Hoopla", fontFamily = libraryTypeface, style = MaterialTheme.typography.titleLarge)
                            val statusText = if (connected) {
                                listOfNotNull(
                                    activePatron?.libraryName ?: "Connected",
                                    session?.email,
                                ).joinToString(" · ")
                            } else {
                                "Not connected"
                            }
                            Text(
                                statusText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (!connected) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "Borrow audiobooks with your library card",
                            fontFamily = libraryTypeface,
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        OutlinedTextField(
                            value = email,
                            onValueChange = { email = it },
                            label = { Text("Email") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text("Password") },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            enabled = !busy && email.isNotBlank() && password.isNotBlank(),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            onClick = {
                                busy = true
                                notice = null
                                noticeIsError = false
                                val enteredEmail = email.trim()
                                val enteredPassword = password
                                password = ""
                                scope.launch {
                                    try {
                                        val signedSession = accountAdapter.signIn(enteredEmail, enteredPassword)
                                        session = signedSession
                                        connected = true
                                        email = ""
                                        syncedSnapshot = accountAdapter.syncBorrowed(refresh = true)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        connected = accountAdapter.isSignedIn()
                                        notice = "Could not connect Hoopla. Check your email, password, and connection."
                                        noticeIsError = true
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                        ) {
                            Text(if (busy) "Signing in…" else "Sign in to Hoopla")
                        }
                        Text(
                            "Your password is sent to Hoopla only to sign in and is never saved.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = { showHowItWorks = !showHowItWorks },
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            Text("How Hoopla works in Kvekk")
                            Icon(
                                if (showHowItWorks) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                modifier = Modifier.padding(start = 8.dp).size(20.dp),
                            )
                        }
                        if (showHowItWorks) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SourceSetupStep("1", "Sign in with your Hoopla account linked to your public library card.")
                                SourceSetupStep(
                                    "2",
                                    "Stream online or download encrypted Widevine DASH audio privately inside Kvekk for offline listening (when Hoopla grants an offline license).",
                                )
                                SourceSetupStep(
                                    "3",
                                    "Protected streams and offline downloads stay inside Kvekk, cannot be exported or cast, and expire automatically when your loan ends. You can always open titles in Hoopla.",
                                )
                            }
                        }
                    }
                }
            } else {
                val currentSession = session
                if (currentSession != null && currentSession.patrons.size > 1) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Library card", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Box {
                                OutlinedButton(
                                    enabled = !busy,
                                    onClick = { patronMenuExpanded = true },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                ) {
                                    Text(activePatron?.libraryName ?: "Choose library card", modifier = Modifier.weight(1f))
                                    Icon(Icons.Rounded.ExpandMore, contentDescription = null)
                                }
                                DropdownMenu(
                                    expanded = patronMenuExpanded,
                                    onDismissRequest = { patronMenuExpanded = false },
                                ) {
                                    currentSession.patrons.forEach { patron ->
                                        DropdownMenuItem(
                                            text = { Text(patron.libraryName) },
                                            onClick = {
                                                patronMenuExpanded = false
                                                busy = true
                                                notice = null
                                                scope.launch {
                                                    try {
                                                        session = accountAdapter.selectPatron(patron.id)
                                                        syncedSnapshot = accountAdapter.syncBorrowed(refresh = true)
                                                    } catch (cancelled: CancellationException) {
                                                        throw cancelled
                                                    } catch (_: Exception) {
                                                        notice = "Could not switch Hoopla library card."
                                                        noticeIsError = true
                                                    } finally {
                                                        busy = false
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        activeSnapshot.remainingBorrows?.summaryLine()?.let { summary ->
                            Text(
                                summary,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton(enabled = !busy, onClick = { sync(refresh = true) }) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Refresh")
                            }
                            TextButton(
                                enabled = !busy,
                                onClick = {
                                    accountAdapter.disconnect()
                                    connected = false
                                    session = null
                                    syncedSnapshot = null
                                    notice = "Hoopla disconnected. Reading history remains in your library."
                                    noticeIsError = false
                                },
                            ) {
                                Text("Disconnect")
                            }
                        }
                    }
                }

                val borrowedItems = activeSnapshot.borrowed
                if (!busy && borrowedItems.isEmpty() && !noticeIsError) {
                    item {
                        Text(
                            "No borrowed audiobooks right now. Search Hoopla to borrow one, or open Hoopla in your browser.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                items(borrowedItems, key = { it.id }) { item ->
                    val saved = localBooks.firstOrNull { it.sourceId == sourceId && it.sourceBookId == item.id }
                    val offlineJob = activeOfflineJob(downloadJobs, item.id)
                    val downloadedOffline = saved?.tracks?.any { it.uri == HooplaPlayback.offlineUri(item.id) } == true ||
                        accountAdapter.hasOfflineDownload(item.id)
                    val itemBusy = busyTitleId == item.id

                    fun startStream() {
                        busyTitleId = item.id
                        notice = null
                        noticeIsError = false
                        scope.launch {
                            try {
                                val imported = accountAdapter.importCatalog(item.toCatalogBook())
                                onPlay(imported)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                notice = "Could not start Hoopla playback. Refresh and try again."
                                noticeIsError = true
                            } finally {
                                busyTitleId = null
                            }
                        }
                    }

                    fun startOfflineDownload() {
                        busyTitleId = item.id
                        notice = null
                        noticeIsError = false
                        scope.launch {
                            try {
                                accountAdapter.acquireOffline(item.toCatalogBook(), saved)
                                downloadActions.openDownloads()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                notice = "Could not queue offline download for \"${item.title}\". You can stream it while online."
                                noticeIsError = true
                            } finally {
                                busyTitleId = null
                            }
                        }
                    }

                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Cover(item.title, HooplaIds.coverUrl(item.artKey), Modifier.size(56.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(item.title, style = MaterialTheme.typography.titleMedium)
                                if (item.authors.isNotEmpty()) {
                                    Text(
                                        item.authors.joinToString(", "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                val subtitleText = if (downloadedOffline) {
                                    "Downloaded offline · ${item.circulation.availabilityLabel()}"
                                } else {
                                    item.circulation.availabilityLabel()
                                }
                                Text(
                                    subtitleText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        when {
                            downloadedOffline -> {
                                Button(
                                    enabled = !busy && !itemBusy,
                                    colors = if (saved?.id == activeBookId) ButtonDefaults.filledTonalButtonColors() else ButtonDefaults.buttonColors(),
                                    onClick = ::startStream,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                ) {
                                    if (itemBusy) {
                                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(6.dp))
                                    } else {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                    }
                                    Text(if (saved?.id == activeBookId) "Playing" else "Play")
                                }
                            }
                            offlineJob != null -> {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        offlineJobStatusText(offlineJob),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (offlineJob.state in TransferStates.active) {
                                        DownloadProgressIndicator(offlineJob.progress.takeIf { offlineJob.progressKnown })
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        OutlinedButton(
                                            onClick = downloadActions.openDownloads,
                                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                        ) {
                                            Text("View download")
                                        }
                                        FilledTonalButton(
                                            enabled = !busy && !itemBusy,
                                            onClick = ::startStream,
                                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                        ) {
                                            Text("Stream now")
                                        }
                                    }
                                }
                            }
                            else -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Button(
                                        enabled = !busy && !itemBusy,
                                        onClick = ::startOfflineDownload,
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    ) {
                                        if (itemBusy) {
                                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                            Spacer(Modifier.width(6.dp))
                                        } else {
                                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                        }
                                        Text("Download for offline")
                                    }
                                    OutlinedButton(
                                        enabled = !busy && !itemBusy,
                                        onClick = ::startStream,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text("Stream now")
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (item.circulation.isRenewable) {
                                TextButton(
                                    enabled = !busy && !itemBusy,
                                    onClick = {
                                        busyTitleId = item.id
                                        notice = null
                                        noticeIsError = false
                                        scope.launch {
                                            try {
                                                accountAdapter.renew(item.id)
                                                syncedSnapshot = runCatching { accountAdapter.syncBorrowed(refresh = false) }.getOrNull() ?: syncedSnapshot
                                                notice = "Renewed \"${item.title}\"."
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (_: Exception) {
                                                notice = "Could not renew \"${item.title}\"."
                                                noticeIsError = true
                                            } finally {
                                                busyTitleId = null
                                            }
                                        }
                                    },
                                ) {
                                    Text("Renew")
                                }
                            }
                            TextButton(
                                enabled = !busy && !itemBusy,
                                onClick = { returningBook = item },
                            ) {
                                Text("Return")
                            }
                            Spacer(Modifier.weight(1f))
                            IconButton(
                                onClick = {
                                    runCatching { uriHandler.openUri(HooplaSource.productUrl(item.id)) }
                                        .onFailure {
                                            notice = "No browser could open Hoopla."
                                            noticeIsError = true
                                        }
                                },
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Open in Hoopla")
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }

            if (busy) {
                item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            }

            notice?.let { message ->
                item {
                    Text(
                        message,
                        color = if (noticeIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            item {
                SourceNavigationRow(
                    title = "Open Hoopla website",
                    subtitle = "hoopladigital.com/my/hoopla",
                    onClick = {
                        runCatching { uriHandler.openUri(HooplaSource.MY_HOOPLA_URL) }
                            .onFailure {
                                notice = "No browser could open Hoopla."
                                noticeIsError = true
                            }
                    },
                )
            }
        }

        returningBook?.let { item ->
            ReturnLoanConfirmDialog(
                title = item.title,
                onConfirm = {
                    returningBook = null
                    busyTitleId = item.id
                    notice = null
                    noticeIsError = false
                    scope.launch {
                        try {
                            accountAdapter.returnTitle(item.id)
                            syncedSnapshot = runCatching { accountAdapter.syncBorrowed(refresh = false) }.getOrNull() ?: syncedSnapshot
                            notice = "Returned \"${item.title}\"."
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            notice = "Could not return \"${item.title}\". Try again or open Hoopla."
                            noticeIsError = true
                        } finally {
                            busyTitleId = null
                        }
                    }
                },
                onDismiss = { returningBook = null },
            )
        }
    }

    private fun activeOfflineJob(jobs: List<TransferJob>, titleId: String): TransferJob? =
        jobs.firstOrNull { job ->
            job.kind == TransferKind.OFFLINE_DRM &&
                job.state != TransferStates.CANCELLED &&
                job.state != TransferStates.READY &&
                job.source.startsWith("${HooplaSource.ID}:") &&
                runCatching {
                    HooplaOfflineReference.decode(job.source.removePrefix("${HooplaSource.ID}:")).second == titleId
                }.getOrDefault(false)
        }

    private fun offlineJobStatusText(job: TransferJob): String = when (job.state) {
        TransferStates.QUEUED -> "Waiting to download"
        TransferStates.RESOLVING -> job.detail?.takeIf(String::isNotBlank) ?: "Preparing offline license"
        TransferStates.DOWNLOADING -> "Downloading offline audio"
        TransferStates.PROCESSING, TransferStates.PUBLISHING -> "Saving offline audio"
        TransferStates.PAUSED -> "Download paused"
        TransferStates.NEEDS_STORAGE -> "Choose an audiobook folder in Downloads"
        TransferStates.FAILED -> "Offline download failed"
        else -> "Download in progress"
    }
}

@Composable
private fun ReturnLoanConfirmDialog(
    title: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Return \"$title\"?") },
        text = {
            Text("This returns the audiobook to your library early and removes any offline download. Your saved book entry and listening progress stay in Kvekk.")
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Return")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Keep loan")
            }
        },
    )
}
