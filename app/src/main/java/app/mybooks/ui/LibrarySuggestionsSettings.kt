package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.mybooks.assistant.NanoEngine
import app.mybooks.assistant.NanoStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Owns the engine only while the feature is on; it reads the model's status and never starts a download. */
@Composable internal fun LibrarySuggestionsModelStatus() {
    val engine = remember { NanoEngine() }
    DisposableEffect(engine) { onDispose { engine.close() } }
    LibrarySuggestionsModelStatusContent(status = engine::status, download = engine::download)
}

/** Sits under the Library suggestions switch: model setup lives here, not in the sheet, and every download is explicit. */
@Composable internal fun LibrarySuggestionsModelStatusContent(status: suspend () -> NanoStatus, download: suspend () -> NanoStatus) {
    var current by remember { mutableStateOf<NanoStatus?>(null) }
    var checkFailed by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var downloadFailed by remember { mutableStateOf(false) }
    var check by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    fun recheck() {
        check?.cancel()
        check = scope.launch {
            try {
                val known = status()
                current = known; checkFailed = false
                if (known == NanoStatus.READY) downloadFailed = false
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { checkFailed = true }
        }
    }
    fun downloadModel() {
        if (downloading) return
        check?.cancel()
        downloading = true; downloadFailed = false; checkFailed = false
        scope.launch {
            try {
                val known = download()
                current = known
                downloadFailed = known != NanoStatus.READY && known != NanoStatus.DOWNLOADING
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { downloadFailed = true }
            finally { downloading = false }
        }
    }
    // Coming back to this screen shows a download that finished elsewhere or a changed device state.
    LifecycleResumeEffect(Unit) {
        if (!downloading) recheck()
        onPauseOrDispose { }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when {
            downloading || current == NanoStatus.DOWNLOADING -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Downloading the on-device model…", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            downloadFailed -> {
                Text("The model didn't finish downloading.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = ::downloadModel) { Icon(Icons.Rounded.Refresh, null); Spacer(Modifier.width(8.dp)); Text("Retry download") }
            }
            checkFailed -> {
                Text("Couldn't check the on-device model.", style = MaterialTheme.typography.bodySmall, color = Muted)
                TextButton(onClick = ::recheck) { Text("Check again") }
            }
            current == NanoStatus.READY -> Text("Gemini Nano is ready for mood searches and summaries.",
                style = MaterialTheme.typography.bodySmall, color = Muted)
            current == NanoStatus.DOWNLOADABLE -> {
                Text("Add Gemini Nano for mood searches and summaries.", style = MaterialTheme.typography.bodySmall, color = Muted)
                TextButton(onClick = ::downloadModel) { Icon(Icons.Rounded.Download, null); Spacer(Modifier.width(8.dp)); Text("Download model") }
            }
            current == NanoStatus.UNAVAILABLE -> Text("Basic suggestions only. Gemini Nano is unavailable.",
                style = MaterialTheme.typography.bodySmall, color = Muted)
            current == NanoStatus.BUSY -> Text("Gemini Nano is busy. Basic suggestions still work.", style = MaterialTheme.typography.bodySmall, color = Muted)
            else -> Text("Checking the on-device model…", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Text("Suggestions are processed on this device.", style = MaterialTheme.typography.bodySmall, color = Muted)
    }
}
