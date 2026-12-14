package app.mybooks.sources.libro

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.mybooks.AudiobookApp
import app.mybooks.data.Book
import app.mybooks.data.hasAudio
import app.mybooks.downloads.TransferStates
import app.mybooks.sources.CatalogBook
import app.mybooks.ui.LocalCompactSourceCard
import app.mybooks.ui.LocalSourceCardPrice
import app.mybooks.ui.SourceOfferActionLabel
import app.mybooks.ui.SourceCardFooter
import app.mybooks.ui.LocalDetailDownloads
import app.mybooks.ui.Cover
import app.mybooks.ui.sources.NativeSourceUi
import app.mybooks.ui.sources.SourceCardPresentation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Injectable account UI operations support labelled fixtures without using real credentials. */
internal interface LibroAccountUi {
    fun isSignedIn(): Boolean
    fun sessionKey(): Long = if (isSignedIn()) 1L else 0L
    suspend fun signIn(email: String, password: String)
    suspend fun library(): List<CatalogBook>
    fun disconnect()
    suspend fun supportsDownload(isbn: String): Boolean = false
}

internal class LibroNativeUi(private val app: AudiobookApp, private val repository: LibroLibraryRepository,
    private val testAccount: LibroAccountUi? = null) : NativeSourceUi {
    override val sourceId = LibroSource.ID
    override val title = "Libro.fm"
    @Composable override fun card() = SourceCardPresentation(Icons.Rounded.ShoppingBag,
        "Connect Libro.fm and listen to audiobooks you own.", "Store", managementLabel = "Manage Libro.fm")
    private val accountAdapter: LibroAccountUi by lazy {
        testAccount ?: object : LibroAccountUi {
            private val backend = LibroAccount.get(app)
            override fun isSignedIn() = backend.isSignedIn()
            override fun sessionKey() = backend.sessionGeneration()
            override suspend fun signIn(email: String, password: String) = backend.signIn(email, password)
            override suspend fun library() = repository.ownedBooks(refresh = true)
            override fun disconnect() { backend.disconnect(); acquisitionRefresh.refresh() }
            override suspend fun supportsDownload(isbn: String) = repository.supportsDownload(isbn)
        }
    }
    private val acquisitionRefresh by lazy { LibroAcquisitionRefresh(accountAdapter) }
    private data class CachedAcquisitionState(val state: LibroAcquisitionState, val checkedAtMs: Long)
    private val stateCache = java.util.concurrent.ConcurrentHashMap<Triple<String, Long, Long>, CachedAcquisitionState>()
    private fun cachedAcquisitionState(isbn: String, generation: Long, sessionKey: Long, signedIn: Boolean): LibroAcquisitionState? {
        if (!signedIn) return LibroAcquisitionState.DISCONNECTED
        val entry = stateCache[Triple(isbn, generation, sessionKey)] ?: return null
        if (System.nanoTime() / 1_000_000 - entry.checkedAtMs >= 120_000L) return null
        return entry.state
    }
    @Composable private fun rememberLibroAcquisitionState(
        isbn: String,
        target: Book?,
        knownOwned: Boolean = false,
        observeLifecycle: Boolean = true,
    ): LibroAcquisitionState {
        val refresh = acquisitionRefresh
        val generation by refresh.changes.collectAsStateWithLifecycle()
        val signedIn = accountAdapter.isSignedIn()
        val sessionKey = accountAdapter.sessionKey()
        val cached = if (knownOwned) null else cachedAcquisitionState(isbn, generation, sessionKey, signedIn)
        var state by remember(isbn, target?.id) {
            mutableStateOf(
                when {
                    target?.hasAudio == true -> LibroAcquisitionState.READY
                    !signedIn -> LibroAcquisitionState.DISCONNECTED
                    cached != null -> cached
                    else -> LibroAcquisitionState.CHECKING
                }
            )
        }
        if (observeLifecycle) {
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            DisposableEffect(lifecycle, refresh) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_STOP -> refresh.stopped()
                        Lifecycle.Event.ON_RESUME -> refresh.resumed()
                        else -> Unit
                    }
                }
                lifecycle.addObserver(observer)
                onDispose { lifecycle.removeObserver(observer) }
            }
        }
        LaunchedEffect(isbn, target?.id, target?.hasAudio, generation, knownOwned, signedIn, sessionKey) {
            if (target?.hasAudio == true) return@LaunchedEffect
            if (!signedIn) {
                state = LibroAcquisitionState.DISCONNECTED
                return@LaunchedEffect
            }
            val currentCached = if (knownOwned) null else cachedAcquisitionState(isbn, generation, sessionKey, signedIn)
            if (currentCached != null) {
                state = currentCached
                return@LaunchedEffect
            }
            state = LibroAcquisitionState.CHECKING
            val resolved = refresh.check(isbn, generation, knownOwned)
            if (!knownOwned && resolved != LibroAcquisitionState.CHECKING && resolved != LibroAcquisitionState.ERROR) {
                stateCache[Triple(isbn, generation, sessionKey)] =
                    CachedAcquisitionState(resolved, System.nanoTime() / 1_000_000)
            }
            state = resolved
        }
        return state
    }
    @Composable private fun account(): LibroAccountUi = accountAdapter
    override fun hasCatalogActions(book: CatalogBook) = book.sourceId == sourceId
    @Composable override fun rememberCanPromoteCatalogDownload(book: CatalogBook, targetBook: Book?): Boolean {
        if (book.sourceId != sourceId || targetBook?.hasAudio == true) return false
        val state = rememberLibroAcquisitionState(book.id, targetBook)
        return accountAdapter.isSignedIn() && state == LibroAcquisitionState.READY
    }
    @Composable override fun CatalogActions(book: CatalogBook) { CatalogAcquisition(book, targetBook = null) }
    @Composable override fun CatalogAcquisition(book: CatalogBook, targetBook: Book?) {
        Acquisition(book, targetBook, showPurchase = true)
    }
    override fun hasBookDownloadActions(book: Book) = book.sourceId == sourceId && !book.hasAudio
    @Composable override fun rememberCanPromoteBookDownload(book: Book): Boolean {
        if (book.sourceId != sourceId || book.hasAudio) return false
        val isbn = book.sourceBookId?.takeIf { Regex("[0-9]{13}").matches(it) } ?: return false
        val state = rememberLibroAcquisitionState(isbn, book)
        return accountAdapter.isSignedIn() && state == LibroAcquisitionState.READY
    }
    @Composable override fun CompactBookActions(book: Book, onDownload: () -> Unit) {
        if (book.sourceId != sourceId || book.hasAudio) return
        book.sourceBookId?.takeIf { Regex("[0-9]{13}").matches(it) }?.let { isbn ->
            Column(Modifier.padding(top = 24.dp)) {
                Acquisition(CatalogBook(sourceId, isbn, book.title, book.author, sourceUrl = LibroSource.productUrl(isbn), isbn = isbn), book)
            }
        }
    }
    @Composable override fun BookMenuItems(book: Book, onDownload: () -> Unit, onDismiss: () -> Unit) {
        if (book.sourceId != sourceId) return
        val uri = LocalUriHandler.current
        book.sourceBookId?.takeIf { Regex("[0-9]{13}").matches(it) }?.let { isbn ->
            DropdownMenuItem(text = { Text("Open on Libro.fm") }, leadingIcon = { Icon(Icons.Rounded.OpenInNew, contentDescription = null) }, onClick = {
                onDismiss()
                runCatching { uri.openUri(LibroSource.productUrl(isbn)) }
            })
        }
    }
    @Composable override fun SearchFailure(query: String) {
        val uri = LocalUriHandler.current
        var error by remember { mutableStateOf<String?>(null) }
        OutlinedButton(onClick = { runCatching { uri.openUri(LibroSource.searchUrl(query)) }.onFailure { error = "No browser could open Libro.fm." } }) { Text("Search Libro.fm in browser") }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    @Composable private fun OfficialEdition(book: CatalogBook) {
        val uri = LocalUriHandler.current
        var error by remember(book.id) { mutableStateOf<String?>(null) }
        val url = book.sourceUrl?.let(LibroSource::canonicalProduct) ?: book.id.takeIf { Regex("[0-9]{13}").matches(it) }?.let(LibroSource::productUrl)
        url?.let { OutlinedButton(onClick = { runCatching { uri.openUri(it) }.onFailure { error = "No browser could open this edition." } }, modifier = Modifier.fillMaxWidth()) { Text("Buy on Libro.fm") } }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    @Composable private fun Acquisition(book: CatalogBook, target: Book?, knownOwned: Boolean = false, showPurchase: Boolean = false) {
        val uri = LocalUriHandler.current
        val refresh = acquisitionRefresh
        val state = rememberLibroAcquisitionState(book.id, target, knownOwned = knownOwned)
        var browserError by remember(book.id) { mutableStateOf<String?>(null) }
        if (target?.hasAudio == true) return
        if (LocalCompactSourceCard.current) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SourceCardFooter(LocalSourceCardPrice.current, when (state) {
                    LibroAcquisitionState.READY, LibroAcquisitionState.FILES -> "In your Libro.fm library"
                    LibroAcquisitionState.CHECKING -> "Checking library…"
                    LibroAcquisitionState.NOT_OWNED -> "Not in Libro.fm library"
                    LibroAcquisitionState.DISCONNECTED -> "Library not connected"
                    LibroAcquisitionState.ERROR -> "Library check failed"
                }) {
                    if (state == LibroAcquisitionState.READY) Column(Modifier.widthIn(max = 180.dp)) { QueuedDownload(book, target) }
                    else {
                        TextButton(onClick = {
                            browserError = null
                            if (state == LibroAcquisitionState.DISCONNECTED || state == LibroAcquisitionState.FILES)
                                runCatching { uri.openUri(LibroSource.LIBRARY_URL) }.onFailure { browserError = "No browser could open your library." }
                            else refresh.refresh()
                        }, enabled = state != LibroAcquisitionState.CHECKING) {
                            Text(if (state == LibroAcquisitionState.FILES) "Open Files" else "Check library", style = MaterialTheme.typography.labelMedium)
                        }
                        if (showPurchase && state.mayOfferPurchase()) FilledTonalButton(onClick = {
                            runCatching { uri.openUri(LibroSource.productUrl(book.id)) }.onFailure { browserError = "No browser could open this edition." }
                        }) { SourceOfferActionLabel("Buy") }
                    }
                }
                if (state == LibroAcquisitionState.FILES) Text("Use Files in your Libro.fm library for this recording's MP3 download.", style = MaterialTheme.typography.bodySmall)
                if (state == LibroAcquisitionState.ERROR) Text("Try again or reconnect in Sources → Libro.fm.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                browserError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
            return
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { when (state) {
                LibroAcquisitionState.CHECKING -> Text("Checking your Libro.fm library…", style = MaterialTheme.typography.bodySmall)
                LibroAcquisitionState.READY -> QueuedDownload(book, target)
                LibroAcquisitionState.FILES -> {
                    Text("Use Files in your Libro.fm library for this recording's MP3 download.", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { runCatching { uri.openUri(LibroSource.LIBRARY_URL) }.onFailure { browserError = "No browser could open your library." } }) { Text("Open Libro.fm Files") }
                }
                LibroAcquisitionState.DISCONNECTED -> Text("Connect Libro.fm in Sources to download owned audiobooks.", style = MaterialTheme.typography.bodySmall)
                LibroAcquisitionState.NOT_OWNED -> Text("This recording is not in your Libro.fm library.", style = MaterialTheme.typography.bodySmall)
                LibroAcquisitionState.ERROR -> Text("Could not check Libro.fm access. Try again or reconnect in Sources → Libro.fm.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            }
            if (state in setOf(LibroAcquisitionState.NOT_OWNED, LibroAcquisitionState.ERROR, LibroAcquisitionState.FILES)) {
                IconButton(onClick = { browserError = null; refresh.refresh() }) {
                    Icon(Icons.Rounded.Refresh, "Refresh Libro.fm library")
                }
            }
            }
            if (showPurchase && state.mayOfferPurchase(target?.hasAudio == true)) OfficialEdition(book)
            browserError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }
    @Composable private fun QueuedDownload(book: CatalogBook, target: Book?) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val actions = LocalDetailDownloads.current
        var busy by remember(book.id) { mutableStateOf(false) }
        var queued by remember(book.id) { mutableStateOf(false) }
        var notice by remember(book.id) { mutableStateOf<String?>(null) }
        fun enqueue() {
            busy = true; notice = null
            scope.launch {
                try { repository.acquire(book, target); queued = true; actions.openDownloads() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { notice = "Could not add this recording to Downloads. Sync your Libro.fm library and try again." }
                finally { busy = false }
            }
        }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
            if (folder != null) scope.launch {
                try {
                    context.contentResolver.takePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    val document = DocumentFile.fromTreeUri(context, folder)
                    check(document?.canWrite() == true)
                    repository.chooseDestination(folder, document?.name ?: "Audiobooks"); enqueue()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { notice = "Choose a writable audiobook folder and try again." }
            }
        }
        Button(enabled = !busy && !queued, onClick = { if (repository.hasDestination()) enqueue() else picker.launch(null) },
            colors = if (LocalCompactSourceCard.current) ButtonDefaults.filledTonalButtonColors() else ButtonDefaults.buttonColors(),
            modifier = (if (LocalCompactSourceCard.current) Modifier else Modifier.fillMaxWidth()).heightIn(min = 48.dp)) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            if (queued || busy) Text(if (queued) "Queued in Downloads" else "Starting…")
            else SourceOfferActionLabel(if (LocalCompactSourceCard.current) "Download" else "Download M4B from Libro.fm")
        }
        notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    @Composable override fun Management(padding: PaddingValues, activeBookId: String?, onPlay: (Book) -> Unit, onDownload: (Book) -> Unit) {
        val account = account()
        val scope = rememberCoroutineScope()
        val uri = LocalUriHandler.current
        val actions = LocalDetailDownloads.current
        val local by repository.libraryBooks.collectAsStateWithLifecycle(initialValue = emptyList())
        val jobs by repository.downloadJobs.collectAsStateWithLifecycle()
        var connected by remember { mutableStateOf(account.isSignedIn()) }
        var books by remember { mutableStateOf<List<CatalogBook>>(emptyList()) }
        var busy by remember { mutableStateOf(false) }
        var notice by remember { mutableStateOf<String?>(null) }
        var email by remember { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        fun sync() {
            busy = true; notice = null
            scope.launch {
                try { books = account.library() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { notice = "Could not load your Libro.fm library. Sync again or reconnect." }
                finally { busy = false }
            }
        }
        LaunchedEffect(account) { if (connected) sync() }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp, 12.dp, 24.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                Text(if (connected) "Connected" else "Not connected", style = MaterialTheme.typography.bodyMedium)
            }
            if (!connected) item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Sign in to download audiobooks you own.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(email, { email = it }, label = { Text("Email") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(password, { password = it }, label = { Text("Password") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(enabled = !busy && email.isNotBlank() && password.isNotBlank(), modifier = Modifier.fillMaxWidth(), onClick = {
                        busy = true; notice = null
                        val enteredEmail = email; val enteredPassword = password; password = ""
                        scope.launch {
                            try { account.signIn(enteredEmail, enteredPassword); connected = true; books = account.library(); email = "" }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { connected = account.isSignedIn(); notice = "Could not connect Libro.fm. Check your sign-in and connection, then try again." }
                            finally { busy = false }
                        }
                    }) { Text(if (busy) "Signing in…" else "Sign in to Libro.fm") }
                    Text("Your password is sent to Libro.fm for sign-in and is not saved.", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (connected) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(enabled = !busy, onClick = ::sync) { Text("Sync library") }
                        TextButton(enabled = !busy, onClick = { account.disconnect(); connected = false; books = emptyList(); notice = null }) { Text("Disconnect") }
                    }
                }
                if (!busy && books.isEmpty() && notice == null) item { Text("No audiobooks found in your Libro.fm library.") }
                items(books, key = { it.id }) { book ->
                    val saved = local.firstOrNull { it.sourceId == sourceId && it.sourceBookId == book.id } ?: local.firstOrNull {
                        it.acquisitionSourceId == sourceId && it.acquisitionUri?.removePrefix("$sourceId:")?.let { payload -> runCatching { LibroDownloadReference.decode(payload).second == book.id }.getOrDefault(false) } == true
                    }
                    val job = jobs.firstOrNull { it.state !in setOf(TransferStates.READY, TransferStates.CANCELLED) && it.source.startsWith("$sourceId:") && runCatching { LibroDownloadReference.decode(it.source.removePrefix("$sourceId:")).second == book.id }.getOrDefault(false) }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Cover(book.title, book.coverUrl, Modifier.size(56.dp))
                            Column(Modifier.weight(1f)) { Text(book.title, style = MaterialTheme.typography.titleMedium); Text(book.author, style = MaterialTheme.typography.bodySmall) }
                        }
                        when {
                            saved?.hasAudio == true -> Button(onClick = { onPlay(saved) }) { Text("Play") }
                            job != null -> TextButton(onClick = actions.openDownloads) { Text("View in Downloads") }
                            else -> Acquisition(book, saved, knownOwned = true)
                        }
                    }
                }
            }
            if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            notice?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            item { TextButton(onClick = { runCatching { uri.openUri(LibroSource.LIBRARY_URL) }.onFailure { notice = "No browser could open your library." } }) { Text("Open my Libro.fm library") } }
        }
    }
}
