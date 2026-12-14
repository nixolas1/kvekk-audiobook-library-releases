package app.mybooks.ui.sources

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import app.mybooks.data.Book
import app.mybooks.data.hasAudio
import app.mybooks.ui.LocalCompactSourceCard
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.kobo.KoboSource
import app.mybooks.sources.kobo.KoboLibraryRepository
import app.mybooks.sources.kobo.matchingOwnedKoboEditions
import app.mybooks.sources.discoveryBook
import app.mybooks.ui.SourceNavigationRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Public catalog details and account-authorized downloads use the normal library workflow. */
internal class KoboNativeUi(
    private val source: KoboSource,
    private val testAccount: KoboAccountUi? = null,
    private val repository: KoboLibraryRepository? = null,
    private val onImportBook: suspend (CatalogBook) -> Unit,
) : NativeSourceUi {
    override val sourceId = KoboSource.ID
    override val title = "Kobo"
    @Composable override fun card() = SourceCardPresentation(
        Icons.AutoMirrored.Rounded.MenuBook,
        "Connect Kobo and listen to audiobooks from your account.",
        "Store", status = "Account and downloads", managementLabel = "Manage Kobo",
    )

    override fun hasCatalogActions(book: CatalogBook) = book.sourceId == sourceId
    @Composable override fun rememberCanPromoteCatalogDownload(book: CatalogBook, targetBook: Book?): Boolean {
        val repo = repository ?: return false
        if (book.sourceId != sourceId || targetBook?.hasAudio == true) return false
        var promotable by remember(repo, book.id, targetBook?.hasAudio) { mutableStateOf(false) }
        LaunchedEffect(repo, book.id, targetBook?.hasAudio) {
            promotable = try {
                repo.isSignedIn() && matchingOwnedKoboEditions(book, repo.ownedBooks()).isNotEmpty()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }
        return promotable
    }
    @Composable override fun CatalogActions(book: CatalogBook) { CatalogAcquisition(book, targetBook = null) }
    @Composable override fun CatalogAcquisition(book: CatalogBook, targetBook: Book?) {
        repository?.let { KoboAcquisitionActions(it, book, targetBook) }
        if (repository == null || !LocalCompactSourceCard.current) OfficialActions(book.sourceUrl)
    }
    override fun hasBookDownloadActions(book: Book) = repository != null && book.sourceId == sourceId && !book.hasAudio
    @Composable override fun rememberCanPromoteBookDownload(book: Book): Boolean {
        if (repository == null || book.sourceId != sourceId || book.hasAudio) return false
        return rememberCanPromoteCatalogDownload(book.discoveryBook(), book)
    }
    @Composable override fun CompactBookActions(book: Book, onDownload: () -> Unit) {
        if (book.sourceId == sourceId && !book.hasAudio) repository?.let { KoboAcquisitionActions(it, book.discoveryBook(), book) }
    }
    @Composable override fun BookMenuItems(book: Book, onDownload: () -> Unit, onDismiss: () -> Unit) {
        if (book.sourceId != sourceId) return
        val uri = LocalUriHandler.current
        val context = LocalContext.current
        fun open(url: String) { onDismiss(); runCatching { uri.openUri(url) }.onFailure {
            android.widget.Toast.makeText(context, "No browser could open this link.", android.widget.Toast.LENGTH_SHORT).show()
        } }
        val product = book.sourceBookId?.takeUnless { runCatching { java.util.UUID.fromString(it) }.isSuccess }?.let { "https://www.kobo.com/audiobook/$it" }
        KoboSource.productUrl(product.orEmpty())?.let { url ->
            DropdownMenuItem(text = { Text("Open edition on Kobo") }, onClick = { open(url) })
        }
        DropdownMenuItem(text = { Text("Open my Kobo library") }, onClick = { open(KoboSource.LIBRARY_URL) })
    }

    @Composable private fun OfficialActions(product: String?) {
        val uri = LocalUriHandler.current
        var error by remember { mutableStateOf<String?>(null) }
        fun open(url: String) { runCatching { uri.openUri(url) }.onFailure { error = "No browser could open this link." } }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            KoboSource.productUrl(product.orEmpty())?.let { url ->
                OutlinedButton(onClick = { open(url) }) { Text("Open edition on Kobo") }
            }
            TextButton(onClick = { open(KoboSource.LIBRARY_URL) }) { Text("Open my Kobo library") }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }

    @Composable override fun SearchFailure(query: String) {
        key(query) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BrowserSearch(query)
                Text("Found an edition? Paste its audiobook link to add book details.", style = MaterialTheme.typography.bodySmall)
                ProductLinkImport()
            }
        }
    }

    @Composable private fun BrowserSearch(query: String) {
        val uri = LocalUriHandler.current
        var message by remember { mutableStateOf<String?>(null) }
        OutlinedButton(enabled = query.isNotBlank(), onClick = {
            runCatching { uri.openUri(KoboSource.searchUrl(query)) }.onFailure { message = "No browser could open this search." }
        }) { Text("Search Kobo in browser") }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }

    @Composable private fun ProductLinkImport() {
        val uri = LocalUriHandler.current
        val scope = rememberCoroutineScope()
        var link by rememberSaveable { mutableStateOf("") }
        var result by remember { mutableStateOf<CatalogBook?>(null) }
        var busy by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf<String?>(null) }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(link, { link = it; result = null; message = null }, label = { Text("Kobo audiobook product link") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(enabled = !busy && link.isNotBlank(), onClick = {
                busy = true; message = null; result = null
                scope.launch {
                    try { result = source.lookupProduct(link) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { message = "Kobo could not load this edition. Try opening it in your browser." }
                    finally { busy = false }
                }
            }) { Text(if (busy) "Loading…" else "Look up edition") }
            KoboSource.productUrl(link)?.let { productUrl ->
                TextButton(onClick = {
                    runCatching { uri.openUri(productUrl) }.onFailure { message = "No browser could open this edition." }
                }) { Text("Open edition in browser") }
            }
            result?.let { book ->
                Text(book.title, style = MaterialTheme.typography.titleMedium)
                Text(book.author)
                Button(enabled = !busy, onClick = {
                    busy = true; message = null
                    scope.launch {
                        try { onImportBook(book); message = "Added book details. Audio has not been downloaded." }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { message = "Could not add this book. Try again." }
                        finally { busy = false }
                    }
                }) { Text("Add book details to library") }
            }
            message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }

    @Composable override fun Management(padding: PaddingValues, activeBookId: String?, onPlay: (Book) -> Unit, onDownload: (Book) -> Unit) {
        val uri = LocalUriHandler.current
        var browserError by remember { mutableStateOf<String?>(null) }
        // App's profile content already consumes the Scaffold insets, as on the Libby screen.
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item { KoboAccountPanel(testAccount, repository, onPlay) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SourceNavigationRow("Open my Kobo library", "Listen in the Kobo app or website.") {
                        runCatching { uri.openUri(KoboSource.LIBRARY_URL) }.onFailure { browserError = "No browser could open your Kobo library." }
                    }
                    browserError?.let { error -> Text(error, color = MaterialTheme.colorScheme.error) }

                }
            } }

        }
    }

}
