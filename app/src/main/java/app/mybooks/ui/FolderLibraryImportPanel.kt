package app.mybooks.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.documentfile.provider.DocumentFile
import app.mybooks.AudiobookApp
import app.mybooks.data.FolderRootPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Read-only scan followed by an explicit, shared review window. It never changes the download destination. */
@Composable internal fun FolderLibraryImportPanel(app: AudiobookApp, folderUri: Uri?, folderName: String?,
    onChooseFolder: () -> Unit, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var preview by remember(folderUri) { mutableStateOf<FolderRootPreview?>(null) }
    var selected by remember(folderUri) { mutableStateOf(emptySet<String>()) }
    var scanning by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var error by remember(folderUri) { mutableStateOf<String?>(null) }
    var result by remember(folderUri) { mutableStateOf<String?>(null) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    fun scan() {
        val uri = folderUri ?: return
        scanJob?.cancel()
        scanJob = scope.launch {
            scanning = true; error = null; result = null
            try {
                val found = app.library.previewFolderRoot(uri)
                ensureActive()
                selected = found.books.filter { it.eligible }.map { it.key }.toSet()
                preview = found
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = "Could not scan this folder. Check access or choose it again." }
            finally { scanning = false }
        }
    }
    DisposableEffect(folderUri) { onDispose { scanJob?.cancel() } }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { if (folderUri == null) onChooseFolder() else scan() },
            enabled = !scanning && !adding, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(if (scanning) "Scanning folder…" else if (folderUri == null) "Choose folder" else "Preview books")
        }
        if (scanning) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = { scanJob?.cancel() }) { Text("Cancel scan") }
        }
        if (preview == null) error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        result?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
    preview?.let { found ->
        val count = selected.size
        AlertDialog(onDismissRequest = { if (!adding) preview = null },
            title = { Text("Review audiobooks") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(folderName ?: "Selected folder", style = MaterialTheme.typography.titleMedium)
                Text(if (found.books.isEmpty()) "No supported audio found. Nothing was added." else
                    "${found.available} new book${if (found.available == 1) "" else "s"} · ${found.alreadyPresent} already in your library" +
                        if (found.repeated > 0) " · ${found.repeated} repeated" else "")
                if (found.skipped > 0) Text("${found.skipped} folders could not be fully scanned. Choose those folders separately to review them.",
                    style = MaterialTheme.typography.bodySmall)
                if (found.books.isNotEmpty()) LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(found.books, key = { it.key }) { candidate ->
                        Row(Modifier.fillMaxWidth().toggleable(value = candidate.key in selected, enabled = candidate.eligible && !adding,
                            role = Role.Checkbox, onValueChange = { checked -> selected = if (checked) selected + candidate.key else selected - candidate.key }),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Checkbox(checked = candidate.key in selected, enabled = candidate.eligible && !adding, onCheckedChange = null)
                            Column(Modifier.weight(1f)) {
                                Text(candidate.book.title, style = MaterialTheme.typography.titleSmall)
                                Text(candidate.book.author, style = MaterialTheme.typography.bodySmall, color = Muted)
                                Text("${candidate.book.tracks.size} audio file${if (candidate.book.tracks.size == 1) "" else "s"}" +
                                    when { candidate.alreadyInLibrary -> " · Already in library"; candidate.repeatedAudio -> " · Repeated audio"; else -> "" },
                                    style = MaterialTheme.typography.bodySmall, color = Muted)
                            }
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (adding) LinearProgressIndicator(Modifier.fillMaxWidth())
            } },
            confirmButton = {
                TextButton(enabled = count > 0 && !adding, onClick = {
                    scope.launch {
                        adding = true; error = null
                        try {
                            result = app.library.confirmFolderRoot(found, selected).summary
                            preview = null
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { error = "Could not add these books. Check folder access, then scan again." }
                        finally { adding = false }
                    }
                }) { Text(if (adding) "Adding…" else "Add $count book${if (count == 1) "" else "s"}") }
            }, dismissButton = { TextButton(enabled = !adding, onClick = { preview = null }) { Text("Cancel") } })
    }
}

/** Standalone entry used by Sources, Profile import and Appearance & storage. */
@Composable internal fun FolderLibraryImportDialog(app: AudiobookApp, initialFolder: Uri? = app.preferences.destination, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var uri by rememberSaveable { mutableStateOf(initialFolder?.toString()) }
    var name by rememberSaveable { mutableStateOf(if (initialFolder == app.preferences.destination) app.preferences.state.value.folderName else "Audiobook folder") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { chosen ->
        if (chosen != null) runCatching {
            context.contentResolver.takePersistableUriPermission(chosen, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val folder = DocumentFile.fromTreeUri(context, chosen)
            check(folder?.canRead() == true)
            uri = chosen.toString(); name = folder?.name ?: "Audiobook folder"; error = null
        }.onFailure { error = "Could not read this folder. Choose it again." }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        SheetSystemBars()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Add from a folder", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
                Text("Review books before adding them. Audio files stay where they are.")
                Text("Scan this folder once. Your download folder stays the same.",
                    style = MaterialTheme.typography.bodyMedium, color = Muted)
                OutlinedButton(onClick = { picker.launch(uri?.let(Uri::parse)) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (uri == null) "Choose folder" else name)
                }
                FolderLibraryImportPanel(app, uri?.let(Uri::parse), name, { picker.launch(null) })
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}
