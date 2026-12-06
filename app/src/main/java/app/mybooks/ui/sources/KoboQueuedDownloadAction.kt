package app.mybooks.ui.sources

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import app.mybooks.data.Book
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.kobo.KoboLibraryRepository
import app.mybooks.ui.LocalDetailDownloads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Shared by the Kobo account shelf and recording detail. The core queue owns every download. */
@Composable
internal fun KoboQueuedDownloadAction(repository: KoboLibraryRepository, recording: CatalogBook,
    targetBook: Book? = null, label: String = "Download from Kobo", secondary: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val actions = LocalDetailDownloads.current
    var busy by remember(recording.id, targetBook?.id) { mutableStateOf(false) }
    var queued by remember(recording.id, targetBook?.id) { mutableStateOf(false) }
    var notice by remember(recording.id, targetBook?.id) { mutableStateOf<String?>(null) }
    var failed by remember(recording.id, targetBook?.id) { mutableStateOf(false) }
    fun enqueue() {
        busy = true; failed = false; notice = null
        scope.launch {
            try {
                repository.acquire(recording, targetBook)
                queued = true
                notice = "Added to Downloads."
                actions.openDownloads()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                failed = true
                notice = "Could not queue Kobo audio. Check Downloads for an existing request, or sync your Kobo library and try again."
            } finally { busy = false }
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder != null) scope.launch {
            try {
                context.contentResolver.takePersistableUriPermission(folder,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                val document = DocumentFile.fromTreeUri(context, folder)
                check(document?.canWrite() == true)
                repository.chooseDestination(folder, document?.name ?: "Audiobooks")
                enqueue()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true; notice = "Choose a writable audiobook folder and try again." }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val download: () -> Unit = { if (repository.hasDestination()) enqueue() else folderPicker.launch(null) }
        val content: @Composable RowScope.() -> Unit = {
            Icon(if (queued) Icons.Rounded.CheckCircle else Icons.Rounded.Download, null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (queued) "Queued in Downloads" else label)
        }
        if (secondary) FilledTonalButton(enabled = !busy && !queued, onClick = download,
            modifier = Modifier.heightIn(min = 48.dp), content = content)
        else Button(enabled = !busy && !queued, onClick = download,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), content = content)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        notice?.let { Text(it, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
