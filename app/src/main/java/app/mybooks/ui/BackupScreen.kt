package app.mybooks.ui

import android.content.Intent
import androidx.documentfile.provider.DocumentFile
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mybooks.AudiobookApp
import app.mybooks.R
import app.mybooks.data.BackupRepository
import app.mybooks.data.LibraryBackup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable internal fun BackupScreen(onSources: () -> Unit = {}, initialRestoreComplete: Boolean = false, onClearLibrary: suspend () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as AudiobookApp
    val repository = remember { BackupRepository(app) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var weeklyBusy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<LibraryBackup?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var preferences by remember { mutableStateOf(false) }
    var restored by remember { mutableStateOf(initialRestoreComplete) }
    var showRestoreHelp by remember { mutableStateOf(false) }
    fun task(block: suspend () -> Unit) { scope.launch {
        busy = true; notice = null
        try { block() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { notice = e.message ?: context.getString(R.string.backup_failed) }
        finally { busy = false }
    } }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) task {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val folder = DocumentFile.fromTreeUri(context, uri)
            check(folder?.canRead() == true) { "Choose a readable audio folder." }
            // Read access is enough to reconnect; do not replace the writable download destination.
            val result = repository.reconnectFolder(uri)
            notice = context.getString(R.string.backup_reconnected, result.reconnected) +
                result.notice?.let { "\n$it" }.orEmpty()
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) task { repository.write(uri, repository.create()); notice = context.getString(R.string.backup_saved) }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) task { preview = repository.read(uri); preferences = false }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(R.string.backup_intro), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.backup_explanation))
        Button(onClick = { save.launch("Kvekk-backup.json") }, enabled = !busy && !weeklyBusy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.backup_save)) }
        OutlinedButton(onClick = { open.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }, enabled = !busy && !weeklyBusy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.backup_open)) }
        if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(stringResource(R.string.backup_busy)) }
        notice?.let { Text(it) }
        if (restored) {
            Text(stringResource(R.string.backup_audio_recovery))
            OutlinedButton(onClick = { folderPicker.launch(app.preferences.destination) }, enabled = !busy && !weeklyBusy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.backup_choose_audio))
            }
            Text(stringResource(R.string.backup_source_reminder))
            TextButton(onClick = onSources, enabled = !busy && !weeklyBusy) { Text(stringResource(R.string.backup_connect_sources)) }
        }
        HorizontalDivider()
        WeeklyBackupSection(app.weeklyBackup, enabled = !busy, onBusyChanged = { weeklyBusy = it })
        HorizontalDivider()
        TextButton(onClick = { showRestoreHelp = !showRestoreHelp }) { Text(stringResource(R.string.backup_restore_help)) }
        if (showRestoreHelp) Text(stringResource(R.string.backup_restore_details), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.backup_private), style = MaterialTheme.typography.bodySmall)
        TextButton(enabled = !busy && !weeklyBusy, onClick = { confirmClear = true }) { Text(stringResource(R.string.library_clear)) }
    }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false },
        title = { Text(stringResource(R.string.library_clear)) },
        text = { Text(stringResource(R.string.library_clear_warning)) },
        confirmButton = { TextButton(enabled = !busy && !weeklyBusy, onClick = { task { onClearLibrary(); confirmClear = false; notice = context.getString(R.string.library_cleared) } }) { Text(stringResource(R.string.library_clear_confirm)) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.backup_cancel)) } })
    preview?.let { backup -> AlertDialog(onDismissRequest = { if (!busy) preview = null },
        title = { Text(stringResource(R.string.backup_preview)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.backup_counts, backup.books.size, backup.bookmarks.size))
            Text(stringResource(R.string.backup_merge))
            ToggleRow(stringResource(R.string.backup_preferences), "", preferences) { preferences = it }
        } },
        confirmButton = { TextButton(enabled = !busy && !weeklyBusy, onClick = { task {
            val result = repository.restore(backup, preferences); preview = null
            restored = true
            notice = context.getString(R.string.backup_restored, result.added, result.kept) + "\n" +
                context.getString(R.string.backup_reconnected, result.reconnected) + result.audioNotice?.let { "\n$it" }.orEmpty()
        } }) { Text(stringResource(R.string.backup_restore)) } },
        dismissButton = { TextButton(enabled = !busy && !weeklyBusy, onClick = { preview = null }) { Text(stringResource(R.string.backup_cancel)) } }) }
}
