package app.mybooks.sources.downpour

import android.graphics.Bitmap
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.documentfile.provider.DocumentFile
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import app.mybooks.ui.SourceLogo
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.AudiobookApp
import app.mybooks.R
import app.mybooks.data.Book
import app.mybooks.data.hasAudio
import app.mybooks.sources.CatalogBook
import app.mybooks.ui.LocalCompactSourceCard
import app.mybooks.ui.LocalSourceCardPrice
import app.mybooks.ui.SourceOfferActionLabel
import app.mybooks.ui.SourceCardFooter
import app.mybooks.ui.LocalDetailDownloads
import app.mybooks.ui.sources.NativeSourceUi
import app.mybooks.ui.sources.SourceCardPresentation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal class DownpourNativeUi(private val app: AudiobookApp, private val repository: DownpourDownloads) : NativeSourceUi {
    override val sourceId = DownpourSource.ID
    override val title = "Downpour"
    @Composable override fun card() = SourceCardPresentation(Icons.Rounded.ShoppingBag,
        stringResource(R.string.downpour_source_description), stringResource(R.string.downpour_source_kind),
        managementLabel = stringResource(R.string.downpour_source_manage))
    @Composable override fun Management(padding: PaddingValues, activeBookId: String?, onPlay: (Book) -> Unit, onDownload: (Book) -> Unit) {
        val uri = LocalUriHandler.current
        var message by remember { mutableStateOf<String?>(null) }
        // Profile already consumes Scaffold insets, matching the Kobo management surface.
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SourceLogo(sourceId, Modifier.size(32.dp))
                Text("Downpour", style = MaterialTheme.typography.headlineSmall)
            }
            Text("Open your Downpour library to manage purchases. Find new audiobooks in Explore.", style = MaterialTheme.typography.bodyMedium)
            Button(onClick = {
                runCatching { uri.openUri(DownpourAccessStore.LIBRARY_URL) }.onFailure { message = "No browser could open your library." }
            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.downpour_open_library)) }
            Text(stringResource(R.string.downpour_purchase_security), style = MaterialTheme.typography.bodySmall)
            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
    override fun hasCatalogActions(book: CatalogBook) = book.sourceId == sourceId && DownpourSource.productUrlOrNull(book.id) != null
    @Composable override fun rememberCanPromoteCatalogDownload(book: CatalogBook, targetBook: Book?): Boolean {
        if (!hasCatalogActions(book) || targetBook?.hasAudio == true) return false
        val observed by repository.access.states.collectAsStateWithLifecycle()
        var tick by remember(book.id) { mutableLongStateOf(0) }
        LaunchedEffect(book.id) { while (true) { delay(15_000); tick++ } }
        val access = remember(observed, tick, book) { repository.access.current(book) }
        return access.status == DownpourAccessStatus.DOWNLOADABLE && access.providerEntryUrl != null
    }
    @Composable override fun CatalogActions(book: CatalogBook) { DownpourBookActions(app, repository, book) }
    @Composable override fun CatalogAcquisition(book: CatalogBook, targetBook: Book?) { DownpourBookActions(app, repository, book, targetBook) }
    override fun hasBookDownloadActions(book: Book) = book.sourceId == sourceId && DownpourSource.productUrlOrNull(book.sourceBookId) != null
    @Composable override fun rememberCanPromoteBookDownload(book: Book): Boolean {
        val productUrl = DownpourSource.productUrlOrNull(book.sourceBookId) ?: return false
        if (book.sourceId != sourceId || book.sourceBookId == null || book.hasAudio) return false
        val catalogBook = remember(book.id, book.sourceBookId, book.title, book.author, productUrl) {
            CatalogBook(sourceId, book.sourceBookId, book.title, book.author, sourceUrl = productUrl)
        }
        return rememberCanPromoteCatalogDownload(catalogBook, book)
    }
    @Composable override fun CompactBookActions(book: Book, onDownload: () -> Unit) {
        val productUrl = DownpourSource.productUrlOrNull(book.sourceBookId) ?: return
        if (book.sourceId == sourceId && book.sourceBookId != null && !book.hasAudio) DownpourBookActions(app, repository,
            CatalogBook(sourceId, book.sourceBookId, book.title, book.author, sourceUrl = productUrl), book)
    }
    @Composable override fun BookMenuItems(book: Book, onDownload: () -> Unit, onDismiss: () -> Unit) {
        if (book.sourceId != sourceId || book.sourceBookId == null) return
        val productUrl = DownpourSource.productUrlOrNull(book.sourceBookId) ?: return
        val uri = LocalUriHandler.current
        fun open(url: String) { onDismiss(); runCatching { uri.openUri(url) }.onFailure {
            android.widget.Toast.makeText(app, "No browser could open Downpour.", android.widget.Toast.LENGTH_SHORT).show()
        } }
        DropdownMenuItem(text = { Text("Open edition on Downpour") }, onClick = { open(productUrl) })
        DropdownMenuItem(text = { Text("Open my Downpour library") }, onClick = { open(DownpourAccessStore.LIBRARY_URL) })
    }

}

/** Product checkout and verified ownership remain separate. A local book or a pasted URL is never an entitlement. */
@Composable internal fun DownpourBookActions(app: AudiobookApp, repository: DownpourDownloads, book: CatalogBook, targetBook: Book? = null) {
    val productUrl = DownpourSource.productUrlOrNull(book.id) ?: return
    val audioOnDevice = targetBook?.hasAudio == true
    if (audioOnDevice && !LocalCompactSourceCard.current) return
    val uri = LocalUriHandler.current
    val observed by repository.access.states.collectAsStateWithLifecycle()
    var tick by remember { mutableLongStateOf(0) }
    LaunchedEffect(book.id) { while (true) { delay(15_000); tick++ } }
    val access = remember(observed, tick, book) { repository.access.current(book) }
    key(book.id, book.isbn, tick / 8) { DownpourAutomaticCheck(repository.access, book) }
    var browserEntry by remember(book.id) { mutableStateOf<String?>(null) }
    var offeredFile by remember(book.id) { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val actions = LocalDetailDownloads.current
    val preferences by app.preferences.state.collectAsStateWithLifecycle()
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder == null) offeredFile = null
        else scope.launch {
            try {
                app.contentResolver.takePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                val document = DocumentFile.fromTreeUri(app, folder)
                check(document?.canWrite() == true)
                app.preferences.update(app.preferences.state.value.copy(folder = folder.toString(), folderName = document?.name ?: "Audiobooks"))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { offeredFile = null; error = "Choose a writable audiobook folder and try again." }
        }
    }
    val statusLabel = when (access.status) {
        DownpourAccessStatus.UNKNOWN -> R.string.downpour_access_unknown
        DownpourAccessStatus.SIGNED_OUT -> R.string.downpour_access_signed_out
        DownpourAccessStatus.OWNED -> R.string.downpour_access_owned
        DownpourAccessStatus.UNOWNED -> R.string.downpour_access_unowned
        DownpourAccessStatus.APP_ONLY -> R.string.downpour_access_app_only
        DownpourAccessStatus.DOWNLOADABLE -> R.string.downpour_access_downloadable
        DownpourAccessStatus.EMPTY_LIBRARY -> R.string.downpour_access_empty_library
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (LocalCompactSourceCard.current) {
            SourceCardFooter(LocalSourceCardPrice.current, stringResource(statusLabel)) {
                TextButton(onClick = { browserEntry = DownpourAccessStore.LIBRARY_URL }) {
                    Text("Check library", style = MaterialTheme.typography.labelMedium)
                }
                if (!audioOnDevice && access.status == DownpourAccessStatus.DOWNLOADABLE && access.providerEntryUrl != null) {
                    FilledTonalButton(onClick = { browserEntry = access.providerEntryUrl }) { SourceOfferActionLabel("Download") }
                } else if (!audioOnDevice && access.status !in setOf(DownpourAccessStatus.OWNED, DownpourAccessStatus.APP_ONLY)) {
                    FilledTonalButton(onClick = {
                        runCatching { uri.openUri(productUrl) }.onFailure { error = app.getString(R.string.book_support_browser_error) }
                    }) { SourceOfferActionLabel("Buy") }
                }
            }
            if (audioOnDevice) Text("Audio is on this device", style = MaterialTheme.typography.bodySmall)
            else if (access.status == DownpourAccessStatus.DOWNLOADABLE) Text(stringResource(R.string.downpour_provider_download), style = MaterialTheme.typography.bodySmall)
        } else {
        OutlinedButton(onClick = {
            runCatching { uri.openUri(productUrl) }.onFailure { error = app.getString(R.string.book_support_browser_error) }
        }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.downpour_open_edition)) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(statusLabel), Modifier.weight(1f).padding(top = 12.dp), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { browserEntry = DownpourAccessStore.LIBRARY_URL }) {
                Text(stringResource(when {
                    access.status == DownpourAccessStatus.UNKNOWN && access.signedInLibrary -> R.string.downpour_check_library
                    access.status == DownpourAccessStatus.SIGNED_OUT || access.status == DownpourAccessStatus.UNKNOWN -> R.string.downpour_sign_in_check
                    else -> R.string.downpour_refresh
                }))
            }
        }
        if (access.status == DownpourAccessStatus.DOWNLOADABLE && access.providerEntryUrl != null) {
            Button(onClick = { browserEntry = access.providerEntryUrl }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.Download, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.downpour_download))
            }
            Text(stringResource(R.string.downpour_provider_download), style = MaterialTheme.typography.bodySmall)
        }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
    browserEntry?.let { entry -> DownpourVerificationBrowser(repository.access, book, entry,
        onDismiss = { browserEntry = null }, onFile = { file -> offeredFile = file; browserEntry = null }) }
    offeredFile?.let { file ->
        if (repository.acceptsPurchasedFile(file)) DownpourAutomaticFileHandoff(
            file, preferences.folder != null, chooseFolder = { folderPicker.launch(null) },
            enqueue = { repository.acquirePurchasedFile(book, targetBook, file, app.transfers) },
            onQueued = { offeredFile = null; actions.openDownloads() },
            onError = { offeredFile = null; error = it })
        else DownpourUnsupportedDeliveryDialog(book, onDismiss = { offeredFile = null })
    }
}

/** A verified supported merchant download goes directly to the normal queue. */
@Composable internal fun DownpourAutomaticFileHandoff(
    file: String, hasDestination: Boolean, chooseFolder: () -> Unit, enqueue: suspend () -> Unit,
    onQueued: () -> Unit, onError: (String) -> Unit,
) {
    var started by remember(file) { mutableStateOf(false) }
    LaunchedEffect(file, hasDestination) {
        if (!hasDestination) chooseFolder()
        else if (!started) {
            started = true
            try { enqueue(); onQueued() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { onError("Could not start this Downpour download. Refresh this edition in your library and try again.") }
        }
    }
    if (hasDestination) Text("Adding to Downloads…", style = MaterialTheme.typography.bodySmall)
}

/** Unsupported provider delivery keeps a browser/import fallback without an extra download confirmation. */
@Composable private fun DownpourUnsupportedDeliveryDialog(book: CatalogBook, onDismiss: () -> Unit) {
    val actions = LocalDetailDownloads.current
    AlertDialog(onDismissRequest = onDismiss, title = { Text(book.title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.downpour_unsupported_delivery))
            actions.importAudio?.let { import -> TextButton(onClick = { onDismiss(); import() }) { Text(stringResource(R.string.book_support_import_audio)) } }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.book_support_close)) } })
}

/** A visible merchant page. Inspect only matching visible edition controls, never private account/shelf JSON or cookies. */
@Composable internal fun DownpourVerificationBrowser(store: DownpourAccessStore, book: CatalogBook, initialUrl: String, onDismiss: () -> Unit, onFile: (String) -> Unit) {
    val uri = LocalUriHandler.current
    val productUrl = DownpourSource.productUrlOrNull(book.id) ?: return
    val session = remember { store.beginSession() }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    fun inspect(view: WebView, file: String? = null) {
        view.evaluateJavascript(DownpourVisiblePage.script(book)) { raw ->
            runCatching {
                val text = app.mybooks.sources.SourceJson.parse(raw).jsonPrimitive.content
                val snapshot = app.mybooks.sources.SourceJson.parse(text).jsonObject
                store.observe(session, book, snapshot.getValue("url").jsonPrimitive.content, snapshot.getValue("html").jsonPrimitive.content)
                if (file != null) {
                    if (snapshot["activeExactDownload"]?.jsonPrimitive?.booleanOrNull == true && store.current(book).status == DownpourAccessStatus.DOWNLOADABLE) onFile(file)
                    else note = view.context.getString(R.string.downpour_unmatched_file)
                }
            }.onFailure { store.invalidate(session) }
        }
    }
    LaunchedEffect(webView) { while (true) { delay(3_000); webView?.let { inspect(it) } } }
    DisposableEffect(Unit) { onDispose { webView?.stopLoading(); webView?.destroy(); webView = null } }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { store.invalidate(session); uri.openUri(DownpourAccessStore.LIBRARY_URL) }) { Text(stringResource(R.string.downpour_use_browser)) }
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.book_support_close)) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { webView?.loadUrl(DownpourAccessStore.LIBRARY_URL) }) { Text(stringResource(R.string.downpour_open_library)) }
                    TextButton(onClick = { webView?.loadUrl(productUrl) }) { Text(stringResource(R.string.downpour_check_edition)) }
                }
                note?.let { Text(it, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall) }
                AndroidView(modifier = Modifier.weight(1f).fillMaxWidth(), factory = { context -> WebView(context).apply {
                    webView = this
                    settings.javaScriptEnabled = true; settings.domStorageEnabled = true
                    settings.allowFileAccess = false; settings.allowContentAccess = false
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) { store.invalidate(session) }
                        override fun onPageFinished(view: WebView, url: String?) { inspect(view) }
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val target = request.url.toString().toHttpUrlOrNull()
                            val official = target?.isHttps == true && target.host in setOf("downpour.com", "www.downpour.com", "account.downpour.com") && target.username.isEmpty() && target.password.isEmpty() && target.port == 443
                            val checkout = target?.pathSegments?.any { it in setOf("cart", "checkout", "checkouts") } == true
                            if (!official || checkout) {
                                store.invalidate(session)
                                if (target?.isHttps == true) runCatching { uri.openUri(target.toString()) }
                                return true
                            }
                            return false
                        }
                    }
                    setDownloadListener { url, _, _, _, _ -> inspect(this, url) }
                    loadUrl(initialUrl)
                } })
            }
        }
    }
}

/** A bounded, noninteractive official-page check reuses only WebView's own session. It never signs in or checks out. */
@Composable private fun DownpourAutomaticCheck(store: DownpourAccessStore, book: CatalogBook) {
    val productUrl = DownpourSource.productUrlOrNull(book.id) ?: return
    val session = remember(book.id, book.isbn) { store.beginAutomaticCheck(book) } ?: return
    var view by remember { mutableStateOf<WebView?>(null) }
    var finished by remember { mutableStateOf(false) }
    var productRequested by remember { mutableStateOf(false) }
    fun inspect(browser: WebView) {
        browser.evaluateJavascript(DownpourVisiblePage.script(book)) { raw ->
            if (!store.isCurrentSession(session)) { finished = true; return@evaluateJavascript }
            runCatching {
                val snapshot = app.mybooks.sources.SourceJson.parse(app.mybooks.sources.SourceJson.parse(raw).jsonPrimitive.content).jsonObject
                val page = snapshot.getValue("url").jsonPrimitive.content
                store.observe(session, book, page, snapshot.getValue("html").jsonPrimitive.content)
                val state = store.current(book).status
                if (state != DownpourAccessStatus.UNKNOWN && !store.current(book).emptyLibraryNotice) finished = true
                else if (!productRequested && store.shouldCheckExactProduct(book)) {
                    productRequested = true
                    browser.loadUrl(productUrl)
                }
            }
        }
    }
    LaunchedEffect(view) {
        val browser = view ?: return@LaunchedEffect
        repeat(20) { if (!finished) { delay(1_000); inspect(browser) } }
        finished = true
    }
    LaunchedEffect(finished) { if (finished) { view?.stopLoading(); view?.destroy(); view = null; store.finishAutomaticCheck(book, session) } }
    DisposableEffect(Unit) { onDispose { view?.stopLoading(); view?.destroy(); view = null; store.finishAutomaticCheck(book, session) } }
    if (!finished) AndroidView(modifier = Modifier.size(1.dp).clearAndSetSemantics {}, factory = { context -> WebView(context).apply {
        view = this
        settings.javaScriptEnabled = true; settings.domStorageEnabled = true
        settings.allowFileAccess = false; settings.allowContentAccess = false
        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(webView: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString().toHttpUrlOrNull() ?: return true
                return !url.isHttps || url.host !in setOf("downpour.com", "www.downpour.com") || url.port != 443 ||
                    url.username.isNotEmpty() || url.password.isNotEmpty() ||
                    url.encodedPath !in setOf("/pages/my-library", "/products/${book.id}")
            }
            override fun onPageFinished(webView: WebView, url: String?) { inspect(webView) }
        }
        loadUrl(DownpourAccessStore.LIBRARY_URL)
    } })
}
