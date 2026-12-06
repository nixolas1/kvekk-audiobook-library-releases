package app.mybooks.ui.sources

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import app.mybooks.R
import app.mybooks.ui.SourceLogo
import app.mybooks.ui.SourceSetupStep
import app.mybooks.ui.Cover
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import app.mybooks.sources.kobo.KoboAccount
import app.mybooks.sources.kobo.KoboBackupBook
import app.mybooks.sources.kobo.KoboLibraryRepository
import app.mybooks.sources.kobo.catalogBook
import app.mybooks.sources.kobo.koboShelfBook
import app.mybooks.sources.kobo.koboShelfJob
import app.mybooks.data.Book
import app.mybooks.data.hasAudio
import app.mybooks.downloads.TransferJob
import app.mybooks.downloads.TransferStates
import app.mybooks.ui.LocalDetailDownloads
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString

/** Injectable account operations keep device-flow fixtures separate from real credentials. */
internal interface KoboAccountUi {
    class Activation(val code: String, val url: String)
    fun isSignedIn(): Boolean
    suspend fun beginActivation(): Activation
    suspend fun pollActivation(): Boolean
    suspend fun library(): List<KoboBackupBook>
    fun disconnect()
}

@Composable
internal fun KoboAccountPanel(testAccount: KoboAccountUi? = null, repository: KoboLibraryRepository? = null, onPlay: (Book) -> Unit = {}, footer: @Composable () -> Unit = {}) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    val downloads = LocalDetailDownloads.current
    val localBooks: List<Book> = repository?.libraryBooks?.collectAsStateWithLifecycle(initialValue = emptyList())?.value ?: emptyList()
    val jobs: List<TransferJob> = repository?.downloadJobs?.collectAsStateWithLifecycle()?.value ?: emptyList()
    val account = testAccount ?: remember(context, repository) {
        val backend = KoboAccount.get(context)
        object : KoboAccountUi {
            override fun isSignedIn() = backend.isSignedIn()
            override suspend fun beginActivation(): KoboAccountUi.Activation {
                val activation = backend.beginActivation()
                return KoboAccountUi.Activation(activation.code, activation.verificationUrl)
            }
            override suspend fun pollActivation() = backend.pollActivation()
            override suspend fun library() = repository?.ownedBooks(refresh = true) ?: backend.library()
            override fun disconnect() = backend.disconnect()
        }
    }
    val scope = rememberCoroutineScope()
    var connected by remember(account) { mutableStateOf(false) }
    var locked by remember { mutableStateOf(false) }
    var activation by remember { mutableStateOf<KoboAccountUi.Activation?>(null) }
    var books by remember { mutableStateOf<List<KoboBackupBook>>(emptyList()) }
    var showInstructions by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(true) }
    var job by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(account) {
        busy = true
        try {
            connected = withContext(Dispatchers.IO) { account.isSignedIn() }
            if (connected) {
                try { books = account.library() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    failed = true
                    message = "Could not load Kobo audiobooks. Sync to try again, or reconnect if authorization expired."
                }
            }
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            locked = true
            failed = true
            message = "Kobo authorization could not be read. Disconnect the saved account, then reconnect."
        } finally { busy = false }
    }
    fun action(failure: String, operation: suspend () -> Unit) {
        busy = true
        failed = false
        message = null
        job = scope.launch {
            try { operation() }
            catch (cancelled: CancellationException) { message = "Kobo action cancelled."; throw cancelled }
            catch (_: Exception) { failed = true; message = failure }
            finally { busy = false }
        }
    }
    fun openActivation(value: KoboAccountUi.Activation) {
        runCatching { uriHandler.openUri(value.url) }.onFailure {
            failed = true
            message = "No browser could open Kobo sign-in. Try opening the sign-in page again."
        }
    }
    val libraryTypeface = remember { FontFamily(Font(R.font.fraunces_semibold, FontWeight.SemiBold)) }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(20.dp)) {
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(10.dp)) {
                    SourceLogo("kobo", Modifier.padding(8.dp))
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Kobo", fontFamily = libraryTypeface, style = MaterialTheme.typography.titleLarge)
                    Text(if (connected) "Connected" else if (activation != null) "Waiting for sign-in" else "Not connected",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (!connected) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (activation == null) "Listen to your Kobo audiobooks" else "Finish signing in", fontFamily = libraryTypeface, style = MaterialTheme.typography.headlineSmall)
                if (activation == null) {
                    Text("Sign in on Kobo's official page. Your password stays with Kobo.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(enabled = !busy && !locked, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                        action("Could not start Kobo sign-in. Check your connection and try again.") {
                            activation = account.beginActivation()
                        }
                    }) { Text("Connect Kobo account") }
                    TextButton(onClick = { showInstructions = !showInstructions }, contentPadding = PaddingValues(0.dp)) { Text("How Kobo downloads work"); Icon(if (showInstructions) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.padding(start = 8.dp).size(20.dp)) }
                    if (showInstructions) {
                        SourceSetupStep("1", "Sign in to Kobo.")
                        SourceSetupStep("2", "Sync your owned audiobooks.")
                        SourceSetupStep("3", "Download audio to your library and start listening.")
                    }
                } else activation?.let { pending ->
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(20.dp)) {
                        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Activation code", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(pending.code, style = MaterialTheme.typography.headlineMedium, fontFamily = FontFamily.Monospace)
                            }
                            TextButton(onClick = { clipboard.setText(AnnotatedString(pending.code)) }) { Text("Copy activation code") }
                        }
                    }
                    SourceSetupStep("1", "Open Kobo sign-in.")
                    SourceSetupStep("2", "Enter this code and approve.")
                    SourceSetupStep("3", "Return here and check the connection.")
                    Button(enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = { openActivation(pending) }) { Text("Open Kobo sign-in") }
                    OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                        action("Could not check Kobo sign-in. Try again, or start a new sign-in if the code expired.") {
                            connected = account.pollActivation()
                            if (connected) {
                                activation = null
                                books = account.library()
                                message = if (books.isEmpty()) "No supported audiobooks found. You can still listen in Kobo." else null
                            } else message = "Kobo has not completed activation yet. Finish in your browser, then check again."
                        }
                    }) { Text("Check Kobo connection") }
                    TextButton(enabled = !busy, onClick = {
                        action("Could not restart Kobo sign-in. Check your connection and try again.") { activation = account.beginActivation() }
                    }) { Text("Start sign-in again") }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Your audiobooks", fontFamily = libraryTypeface, style = MaterialTheme.typography.headlineSmall)
                TextButton(enabled = !busy, onClick = {
                    action("Could not sync Kobo. Try again, or reconnect your account if authorization expired.") {
                        books = emptyList()
                        books = account.library()
                        message = if (books.isEmpty()) "No supported audiobooks found. You can still listen in Kobo." else null
                    }
                }) { Text("Sync Kobo library") }
            }
            if (books.isEmpty() && !busy && message == null) Text("Sync your Kobo library to find supported audiobooks.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            books.forEach { book ->
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val local = koboShelfBook(book.id, localBooks)
                    val download = koboShelfJob(book.id, jobs)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        (local?.coverUrl ?: book.coverUrl)?.let { cover -> Cover(book.title, cover, Modifier.size(56.dp)) }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(book.title, style = MaterialTheme.typography.titleMedium)
                            if (book.author.isNotBlank()) Text(book.author, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    when {
                        local?.hasAudio == true -> Button(onClick = { onPlay(local) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Play")
                        }
                        download != null -> {
                            Text(when (download.state) {
                                TransferStates.QUEUED -> "Waiting to download"
                                TransferStates.RESOLVING -> "Preparing download"
                                TransferStates.DOWNLOADING -> "Downloading"
                                TransferStates.PROCESSING -> "Checking audio"
                                TransferStates.PUBLISHING -> "Saving audio"
                                TransferStates.PAUSED -> "Paused"
                                TransferStates.NEEDS_STORAGE -> "Choose an audiobook folder in Downloads"
                                TransferStates.FAILED -> "Download failed"
                                else -> "Download in progress"
                            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (download.state in TransferStates.active) {
                                app.mybooks.ui.DownloadProgressIndicator(download.progress.takeIf { download.progressKnown })
                            }
                            TextButton(onClick = downloads.openDownloads) { Text("View download") }
                        }
                        repository != null -> KoboQueuedDownloadAction(repository, book.catalogBook(), local, label = "Download audio", secondary = true)
                        else -> FilledTonalButton(enabled = false, onClick = {}, modifier = Modifier.heightIn(min = 48.dp)) { Text("Download audio") }
                    }
                }
                HorizontalDivider(Modifier.padding(top = 16.dp))
            }
        }
        if (busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Connecting to Kobo…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (job != null) TextButton(onClick = { job?.cancel() }) { Text("Cancel Kobo action") }
        }
        message?.let { Text(it, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
        Text("Downloads use your audiobook folder and appear in Library when ready. Progress and cancellation are available in Downloads.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        footer()
        if (connected) {
            TextButton(enabled = !busy, contentPadding = PaddingValues(0.dp), onClick = {
                action("Could not disconnect Kobo. Try again.") {
                    withContext(Dispatchers.IO) { account.disconnect() }
                    connected = false; books = emptyList(); activation = null
                    message = "Kobo disconnected. Saved audio and library books remain on this device."
                }
            }) { Text("Disconnect Kobo account") }
        }
        if (locked && !connected) {
            TextButton(enabled = !busy, contentPadding = PaddingValues(0.dp), onClick = {
                action("Could not remove saved Kobo authorization. Try again.") {
                    withContext(Dispatchers.IO) { account.disconnect() }
                    locked = false; activation = null
                    message = "Saved Kobo authorization removed. You can reconnect now."
                }
            }) { Text("Disconnect saved Kobo account") }
        }
    }
}
