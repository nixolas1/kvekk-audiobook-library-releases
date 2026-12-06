package app.mybooks.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.R
import app.mybooks.data.WeeklyBackupManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Scheduling is optional; the manual save and restore actions remain independent. */
@Composable
internal fun WeeklyBackupSection(manager: WeeklyBackupManager, enabled: Boolean, onBusyChanged: (Boolean) -> Unit) {
    val state by manager.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var chooseFile by remember { mutableStateOf(false) }
    var overwrite by remember { mutableStateOf<Uri?>(null) }
    fun task(block: suspend () -> Unit) { scope.launch {
        working = true; onBusyChanged(true); error = null
        try { block() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: context.getString(R.string.backup_failed) }
        finally { working = false; onBusyChanged(false) }
    } }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) task { manager.enable(uri) }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> overwrite = uri }
    val available = enabled && !working && !state.running
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.weekly_backup_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.weekly_backup_summary), style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = state.enabled, enabled = available, onCheckedChange = { checked ->
                if (checked) chooseFile = true else task { manager.disable() }
            })
        }
        if (state.enabled) {
            state.documentName?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            state.lastSuccessAt?.let { time ->
                Text(stringResource(R.string.weekly_backup_last_saved, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time))), style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = available, onClick = { task { manager.runNow() } }) { Text(stringResource(R.string.weekly_backup_now)) }
                TextButton(enabled = available, onClick = { chooseFile = true }) { Text(stringResource(R.string.weekly_backup_change)) }
            }
        }
        if (working || state.running) LinearProgressIndicator(Modifier.fillMaxWidth())
        (error ?: state.lastError)?.let {
            Text(stringResource(R.string.weekly_backup_error, it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.weekly_backup_recovery), style = MaterialTheme.typography.bodySmall)
        }
    }
    if (chooseFile) AlertDialog(onDismissRequest = { chooseFile = false },
        title = { Text(stringResource(R.string.weekly_backup_choose)) },
        text = { Text(stringResource(R.string.weekly_backup_picker_help)) },
        confirmButton = { TextButton(onClick = { chooseFile = false; create.launch("Kvekk-weekly-backup.json") }) { Text(stringResource(R.string.weekly_backup_create)) } },
        dismissButton = { TextButton(onClick = { chooseFile = false; open.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) { Text(stringResource(R.string.weekly_backup_existing)) } })
    overwrite?.let { uri -> AlertDialog(onDismissRequest = { overwrite = null },
        title = { Text(stringResource(R.string.weekly_backup_overwrite_title)) },
        text = { Text(stringResource(R.string.weekly_backup_overwrite_detail)) },
        confirmButton = { TextButton(onClick = { overwrite = null; task { manager.enable(uri, overwriteConfirmed = true) } }) { Text(stringResource(R.string.weekly_backup_replace)) } },
        dismissButton = { TextButton(onClick = { overwrite = null }) { Text(stringResource(R.string.backup_cancel)) } }) }
}
