package app.mybooks.ui

import android.Manifest
import android.os.Build
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.AudiobookApp
import app.mybooks.data.Book
import app.mybooks.downloads.*
import app.mybooks.sources.audiobookshelf.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Receipt presentation shared by Downloads and Sources; never infers an indexed item from acceptance. */
@Composable internal fun AudiobookshelfUploadStatus(repository: AudiobookshelfRepository, book: Book) {
    val state by repository.state.collectAsStateWithLifecycle()
    val receipt = state.let { repository.uploadReceipt(book.id) } ?: return
    val handler = LocalUriHandler.current
    val name = state.uploadJobs.lastOrNull { it.book.id == book.id && it.libraryId == receipt.libraryId }?.libraryName
        ?: state.connection?.libraryName ?: "Audiobookshelf"
    val copy = when (receipt.status) {
        "accepted" -> if (receipt.cleanupStatus == "removed") "On $name · Local audio deleted" else if (receipt.cleanupStatus == "partial") "On $name · Some local audio kept" else if (receipt.cleanupStatus == "kept") "On $name · Local audio kept" else if (receipt.itemId == null) "Sent to $name · Open library" else "On $name · Open"
        "blocked-duplicate" -> "Possible matching book on $name · Check server"
        else -> "$name didn't confirm the upload · Check server"
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { repository.uploadLink(receipt)?.let(handler::openUri) },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(if (receipt.status == "accepted") Icons.Rounded.CheckCircleOutline else Icons.Rounded.Info, null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(copy, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(Icons.Rounded.OpenInNew, "Open on server", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
    }
}

private val LocalAudiobookshelfUploadRequest = staticCompositionLocalOf<((Book) -> Unit)?> { null }

/** The dialog outlives the dropdown that requested it. */
@Composable internal fun AudiobookshelfUploadHost(repository: AudiobookshelfRepository, content: @Composable () -> Unit) {
    var requested by remember { mutableStateOf<Book?>(null) }
    CompositionLocalProvider(LocalAudiobookshelfUploadRequest provides { requested = it }, content = content)
    requested?.let { AudiobookshelfUploadScreen(repository, it, onBack = { requested = null }) }
}

@Composable internal fun AudiobookshelfUploadMenuItem(repository: AudiobookshelfRepository, book: Book, onDismiss: () -> Unit) {
    val state by repository.state.collectAsStateWithLifecycle()
    val receipt = state.let { repository.uploadReceipt(book.id) }
    if (!repository.canUpload(book) && receipt == null) return
    val request = LocalAudiobookshelfUploadRequest.current
    val handler = LocalUriHandler.current
    val context = LocalContext.current
    DropdownMenuItem(text = { Text(if (receipt == null) "Send to Audiobookshelf" else "Open on Audiobookshelf") },
        leadingIcon = { Icon(if (receipt == null) Icons.Rounded.CloudUpload else Icons.Rounded.OpenInNew, null) },
        trailingIcon = { if (receipt != null) Text(if (receipt.status == "accepted") "Sent" else "Check upload", style = MaterialTheme.typography.labelSmall) },
        onClick = {
            onDismiss()
            if (receipt == null) request?.invoke(book)
            else repository.uploadLink(receipt)?.let { url -> runCatching { handler.openUri(url) }.onFailure {
                android.widget.Toast.makeText(context, "No browser could open your server.", android.widget.Toast.LENGTH_SHORT).show()
            } }
        })
}

/** A normal action row; receipts replace sending with a server link. */
@Composable internal fun AudiobookshelfUploadAction(repository: AudiobookshelfRepository, book: Book, compact: Boolean = false) {
    val state by repository.state.collectAsStateWithLifecycle()
    val receipt = state.let { repository.uploadReceipt(book.id) }
    if (!repository.canUpload(book) && receipt == null) return
    var open by remember(book.id) { mutableStateOf(false) }
    val handler = LocalUriHandler.current
    ListItem(headlineContent = { Text(if (receipt == null) "Send to Audiobookshelf" else "${if (receipt.status == "accepted") "Sent" else "Check upload"} · Open on server") },
        supportingContent = { Text(if (receipt == null) "Send portable audio to your server" else "Your local audio stays on this phone") },
        leadingContent = { Icon(Icons.Rounded.CloudUpload, null) },
        modifier = Modifier.fillMaxWidth().clickable { if (receipt == null) open = true else repository.uploadLink(receipt)?.let(handler::openUri) })
    if (open) AudiobookshelfUploadScreen(repository, book, onBack = { open = false })
}

/** Finished-book storage action. Destination selection is the single authorization step. */
@Composable internal fun FinishedBookArchiveAction(repository: AudiobookshelfRepository, book: Book) {
    val state by repository.state.collectAsStateWithLifecycle()
    val receipt = state.let { repository.uploadReceipt(book.id) }
    if (!book.finished) return
    if (!repository.canUpload(book)) {
        if (receipt?.cleanupStatus != null) {
            AudiobookshelfUploadStatus(repository, book)
            receipt.cleanupMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        return
    }
    var open by remember(book.id) { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(min = 48.dp)) {
        Icon(Icons.Rounded.CloudUpload, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(if (receipt != null) "Check upload and local audio" else "Upload and delete local audio")
    }
    if (open) AudiobookshelfUploadScreen(repository, book, onBack = { open = false }, deleteLocalAfterUpload = true)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun AudiobookshelfUploadScreen(repository: AudiobookshelfRepository, book: Book, onBack: () -> Unit,
    loadLibraries: suspend () -> List<AudiobookshelfLibrary> = repository::libraries,
    transferJobs: List<TransferJob>? = null,
    deleteLocalAfterUpload: Boolean = false,
) {
    val context = LocalContext.current
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val transfers = (context.applicationContext as AudiobookApp).transfers
    val observedJobs by transfers.jobs.collectAsStateWithLifecycle()
    val jobs = transferJobs ?: observedJobs
    val state by repository.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val handler = LocalUriHandler.current
    var libraries by remember { mutableStateOf<List<AudiobookshelfLibrary>>(emptyList()) }
    var selected by remember { mutableStateOf<Pair<AudiobookshelfLibrary, String>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var starting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val uploadIds = state.uploadJobs.filter { it.book.id == book.id && it.connectionId == state.connection?.id && it.accountId == state.connection?.accountId }.map { "abs-upload:${it.id}" }.toSet()
    val job = jobs.lastOrNull { it.kind == TransferKind.UPLOAD && it.source in uploadIds }
    val receipt = state.let { repository.uploadReceipt(book.id) }
    val totalBytes = book.tracks.takeIf { tracks -> tracks.all { it.sizeBytes > 0 } }?.sumOf { it.sizeBytes } ?: 0L
    val savedTarget = state.uploadJobs.lastOrNull { "abs-upload:${it.id}" == job?.source }
        ?: state.uploadJobs.lastOrNull { it.book.id == book.id && it.libraryId == receipt?.libraryId && it.connectionId == state.connection?.id && it.accountId == state.connection?.accountId }
    val busy = starting || job?.state == TransferStates.QUEUED || job?.state in TransferStates.active
    LaunchedEffect(repository, state.connection?.id) {
        try { libraries = loadLibraries(); selected = (libraries.firstOrNull { it.id == savedTarget?.libraryId } ?: libraries.firstOrNull())?.let { lib -> (lib.folders.firstOrNull { it.id == savedTarget?.folderId } ?: lib.folders.firstOrNull())?.let { lib to it.id } } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Connect Audiobookshelf in Sources first." }
        finally { loading = false }
    }
    Dialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        SheetSystemBars()
        Scaffold(modifier = Modifier.fillMaxSize(), topBar = {
            TopAppBar(title = { Text(if (deleteLocalAfterUpload) "Archive finished book" else "Send to Audiobookshelf") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "Back") } })
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(book.title, style = MaterialTheme.typography.headlineSmall)
                Text("Destination", style = MaterialTheme.typography.titleMedium)
                state.connection?.endpoint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                libraries.forEach { library -> library.folders.forEachIndexed { index, folder ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(selected = selected?.let { it.first.id == library.id && it.second == folder.id } == true, role = Role.RadioButton, enabled = !busy && receipt == null && job?.state !in setOf(TransferStates.FAILED, TransferStates.PAUSED), onClick = { selected = library to folder.id }), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        RadioButton(selected?.let { it.first.id == library.id && it.second == folder.id } == true, onClick = null, enabled = !busy && receipt == null && job?.state !in setOf(TransferStates.FAILED, TransferStates.PAUSED))
                        Column { Text(library.name); Text(folder.fullPath.ifBlank { "Folder ${index + 1}" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                } }
                if (!loading && libraries.none { it.folders.isNotEmpty() } && error == null) Text("No upload folder is available. Check your Audiobookshelf library and upload permission.", color = MaterialTheme.colorScheme.error)
                if (deleteLocalAfterUpload) Text("Upload the files below to the selected folder, then delete these local files, including imported originals, only after Kvekk verifies the complete server copy. Your library entry and progress stay.", style = MaterialTheme.typography.bodyMedium)
                HorizontalDivider()
                if (deleteLocalAfterUpload) Text("Files to upload, then delete", style = MaterialTheme.typography.titleMedium)
                book.tracks.forEachIndexed { index, track ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row { Text(track.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium); Spacer(Modifier.width(12.dp)); Text(formatBytes(track.sizeBytes) ?: "Size unknown", style = MaterialTheme.typography.bodySmall) }
                        if (deleteLocalAfterUpload && !track.managed) Text("Imported original · will be deleted", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (busy && job != null && track.sizeBytes > 0 && book.tracks.take(index).all { it.sizeBytes > 0 }) {
                            val completedBefore = book.tracks.take(index).sumOf { it.sizeBytes }
                            val fraction = ((job.downloadedBytes - completedBefore).toFloat() / track.sizeBytes).coerceIn(0f, 1f)
                            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
                Text("Total · ${formatBytes(totalBytes) ?: "Size unknown"}", style = MaterialTheme.typography.titleSmall)
                Text("Kvekk won't send a book again once the server has it; same-name files in the destination folder are replaced", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                when {
                    busy -> {
                        if (job?.progressKnown == true) LinearProgressIndicator(progress = { job.progress }, modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("${job?.detail ?: "Preparing upload"} · You can leave this screen")
                        if (deleteLocalAfterUpload) Text("Local audio stays until the server copy is verified.", style = MaterialTheme.typography.bodySmall)
                        job?.let { TextButton(onClick = { transfers.cancel(it.id) }, modifier = Modifier.heightIn(min = 48.dp)) { Icon(Icons.Rounded.Close, null); Spacer(Modifier.width(8.dp)); Text("Cancel upload") } }
                    }
                    receipt?.status == "accepted" -> {
                        Text(if (deleteLocalAfterUpload) when (receipt.cleanupStatus) {
                            "removed" -> "Uploaded and verified. Local audio deleted."
                            "partial" -> "Server copy verified. Some local audio kept."
                            "verified" -> "Server copy verified. Finishing local cleanup."
                            else -> "Uploaded. Local audio kept."
                        } else "Sent. Audiobookshelf adds it after its next scan.")
                        if (deleteLocalAfterUpload) receipt.cleanupMessage?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                        AudiobookshelfUploadStatus(repository, book)
                        if (deleteLocalAfterUpload && receipt.cleanupStatus != "removed") {
                            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            Button(enabled = selected != null && !loading, onClick = {
                                val target = selected ?: return@Button
                                starting = true; error = null
                                scope.launch {
                                    try { repository.enqueueUpload(book, target.first, target.second, transfers, deleteLocalAfterUpload = true) }
                                    catch (cancelled: CancellationException) { throw cancelled }
                                    catch (failure: Exception) { error = failure.message ?: "Could not verify the server copy. Local audio kept." }
                                    finally { starting = false }
                                }
                            }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Verify server copy and delete local audio") }
                        }
                    }
                    receipt != null -> {
                        if (deleteLocalAfterUpload) Text("Local audio kept. Check the server before trying again.")
                        AudiobookshelfUploadStatus(repository, book)
                    }
                    else -> {
                        (error ?: job?.error)?.let { Text(if (deleteLocalAfterUpload) "Local audio kept. $it" else it, color = MaterialTheme.colorScheme.error) }
                        Button(enabled = selected != null && !loading && (job?.state !in setOf(TransferStates.FAILED, TransferStates.PAUSED) || selected?.let { it.first.id == savedTarget?.libraryId && it.second == savedTarget?.folderId } == true), modifier = Modifier.fillMaxWidth(), onClick = {
                            val target = selected ?: return@Button
                            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            starting = true; error = null
                            scope.launch { try {
                                if (!deleteLocalAfterUpload && job != null && job.state in setOf(TransferStates.FAILED, TransferStates.PAUSED)) transfers.resume(job.id)
                                else repository.enqueueUpload(book, target.first, target.second, transfers, deleteLocalAfterUpload = deleteLocalAfterUpload)
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (failure: Exception) { error = failure.message ?: "Upload could not start" }
                            finally { starting = false } }
                        }) { Text(if (job?.state in setOf(TransferStates.FAILED, TransferStates.PAUSED)) "Retry" else if (deleteLocalAfterUpload) "Upload and delete local audio" else "Upload ${book.tracks.size} ${if (book.tracks.size == 1) "file" else "files"} · ${formatBytes(totalBytes) ?: "Size unknown"}") }
                    }
                }
            }
        }
    }
}
