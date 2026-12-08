package app.mybooks.ui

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
import app.mybooks.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@Composable internal fun LibraryRecoveryScreen(onRetry: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            exporting = true
            try {
                message = try { withContext(Dispatchers.IO) {
                    val root = context.getDatabasePath("library.db")
                    val files = listOf(root, java.io.File(root.path + "-wal"), java.io.File(root.path + "-shm")).filter { it.exists() }
                    check(files.isNotEmpty()) { "No library files were found." }
                    val output = context.contentResolver.openOutputStream(uri, "wt") ?: error("Cannot write this file.")
                    ZipOutputStream(output).use { zip -> files.forEach { file -> zip.putNextEntry(ZipEntry(file.name)); file.inputStream().use { it.copyTo(zip) }; zip.closeEntry() } }
                }; context.getString(R.string.recovery_saved) }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { context.getString(R.string.backup_failed) }
            } finally { exporting = false }
        }
    }
    Surface(Modifier.fillMaxSize()) { Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Text(stringResource(R.string.recovery_title), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.recovery_body))
        Button(enabled = !exporting, onClick = { export.launch("Kvekk-recovery.zip") }) { Text(stringResource(R.string.recovery_export)) }
        OutlinedButton(enabled = !exporting, onClick = onRetry) { Text(stringResource(R.string.recovery_retry)) }
        message?.let { Text(it) }
    } }
}
