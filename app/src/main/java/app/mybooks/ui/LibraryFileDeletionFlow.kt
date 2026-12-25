package app.mybooks.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.playback.AudibleEncryptedPlayback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Explicit user-only deletion. Merely previewing or granting access never deletes audio. */
@Composable internal fun LibraryFileDeletionFlow(
    app: AudiobookApp, bookIds: Set<String>, onBeforeDelete: suspend (Set<String>) -> Unit,
    onAfterDelete: suspend (AudioFileDeletionResult) -> Unit = {}, onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine = remember(app) { AudioFileDeletionEngine(context, app.library,
        protectedDelete = { file ->
            val encryptedJobId = AudibleEncryptedPlayback.jobId(file.uri)
            if (encryptedJobId != null) {
                app.transfers.removeEncryptedAudio(encryptedJobId, notifyLibrary = false)
            } else {
                val id = requireNotNull(file.packageId) { "This offline package has no download reference." }
                app.transfers.removeOffline(id, protectedPackage = app.audibleOffline.owns(file.uri))
                true
            }
        }, protectedExists = { file ->
            val encryptedJobId = AudibleEncryptedPlayback.jobId(file.uri)
            if (encryptedJobId != null) app.transfers.hasEncryptedAudio(encryptedJobId)
            else if (app.audibleOffline.owns(file.uri)) app.audibleOffline.packageExists(file.uri)
            else app.transfers.streamingPackageExists(requireNotNull(file.packageId))
        }) }
    var plan by remember(bookIds) { mutableStateOf<AudioFileDeletionPlan?>(null) }
    var result by remember(bookIds) { mutableStateOf<AudioFileDeletionResult?>(null) }
    var busy by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var accessTarget by remember { mutableStateOf<AudioFileDeletionItem?>(null) }
    var requestedOriginal by remember { mutableStateOf<String?>(null) }
    suspend fun refresh() { plan = engine.preview(bookIds) }
    LaunchedEffect(bookIds) {
        busy = true
        try { refresh() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "Files could not be checked. No files were deleted." }
        finally { busy = false }
    }
    val permissionPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { activityResult ->
        val original = requestedOriginal
        requestedOriginal = null
        val intent = activityResult.data
        val uri = intent?.data
        if (activityResult.resultCode != Activity.RESULT_OK || uri == null || original == null) {
            error = "Access unchanged. No files were deleted."
        } else scope.launch {
            busy = true
            try {
                if (engine.grantRecoveryUri(original, uri.toString())) {
                    refresh(); result = null; error = "Access updated. Review the files and confirm deletion."
                } else error = "This selection does not provide writable access to the original file. No files were deleted."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Access could not be updated. No files were deleted." }
            finally { busy = false }
        }
    }
    val mediaPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { activityResult ->
        scope.launch {
            busy = true
            try {
                refresh()
                error = if (activityResult.resultCode == Activity.RESULT_OK) "Access updated. Review the files and confirm deletion." else "Access unchanged. No additional files were deleted."
                // Permission is not a second deletion confirmation.
                result = null
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Files could not be checked. Try again." }
            finally { busy = false }
        }
    }
    fun requestAccess(file: AudioFileDeletionItem) {
        if (file.access == AudioFileDeleteAccess.NeedsMediaStoreAccess && Build.VERSION.SDK_INT >= 30) {
            try {
                val request = MediaStore.createWriteRequest(context.contentResolver, listOf(Uri.parse(file.uri)))
                mediaPermission.launch(IntentSenderRequest.Builder(request.intentSender).build())
            } catch (_: Exception) { error = "Android could not request access to this file. No files were deleted." }
        } else accessTarget = file
    }
    val current = plan
    LibraryFileDeletionDialog(current, result, busy, error,
        onRequestAccess = ::requestAccess,
        onConfirm = {
            val confirmed = plan ?: return@LibraryFileDeletionDialog
            scope.launch {
                busy = true; deleting = true; error = null
                try {
                    val affected = confirmed.files.filter { it.access == AudioFileDeleteAccess.Ready }.flatMap { it.bookIds }.toSet()
                    val stillEncrypted = confirmed.files.filter { file ->
                        file.access == AudioFileDeleteAccess.Ready && AudibleEncryptedPlayback.owns(file.uri) &&
                            file.bookIds.all { bookId -> app.library.dao.book(bookId)?.tracks?.any { it.uri == file.uri } == true }
                    }.toSet()
                    onBeforeDelete(affected)
                    val encryptedOutcomes = LinkedHashMap<AudioFileDeletionItem, AudioFileDeleteOutcome>(stillEncrypted.size)
                    for (file in stillEncrypted) {
                        val jobId = AudibleEncryptedPlayback.jobId(file.uri)!!
                        val removed = app.transfers.removeEncryptedAudio(jobId)
                        app.library.forgetEncryptedAudio(jobId)
                        encryptedOutcomes[file] = if (removed && !app.transfers.hasEncryptedAudio(jobId)) {
                            AudioFileDeleteOutcome(file, AudioFileDeleteStatus.Deleted)
                        } else {
                            AudioFileDeleteOutcome(file, AudioFileDeleteStatus.Failed, "Could not cancel or delete this encrypted download; kept.")
                        }
                    }
                    val remaining = confirmed.files.filter { it !in stillEncrypted }
                    val engineOutcomes = if (remaining.isNotEmpty()) {
                        engine.delete(confirmed.copy(files = remaining)).items.associateBy { it.file }
                    } else emptyMap()
                    val outcome = AudioFileDeletionResult(confirmed.files.map { file ->
                        encryptedOutcomes[file] ?: engineOutcomes.getValue(file)
                    })
                    result = outcome
                    onAfterDelete(outcome)
                }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = "Deletion could not finish. Files that could not be deleted stay linked to their books."; refresh() }
                finally { busy = false; deleting = false }
            }
        },
        onRecovery = { sender -> mediaPermission.launch(IntentSenderRequest.Builder(sender).build()) },
        onDismiss = { if (!deleting) onDismiss() }, canDismiss = !deleting)
    accessTarget?.let { file -> AlertDialog(onDismissRequest = { accessTarget = null },
        title = { Text("Allow file deletion") },
        text = { Text("Choose the original ${file.name} or its containing folder and allow write access. Selecting access does not delete anything; you will review the files again.") },
        confirmButton = { Column {
            TextButton(onClick = {
                accessTarget = null; requestedOriginal = file.uri
                permissionPicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(file.uri))
                })
            }) { Text("Choose original file") }
            TextButton(onClick = {
                accessTarget = null; requestedOriginal = file.uri
                permissionPicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                    putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(file.uri))
                })
            }) { Text("Choose containing folder") }
        } }, dismissButton = { TextButton(onClick = { accessTarget = null }) { Text("Cancel") } }) }
}

/** A reviewable exact-file boundary used by the real flow and isolated native fixtures. */
@Composable internal fun LibraryFileDeletionDialog(
    plan: AudioFileDeletionPlan?, result: AudioFileDeletionResult?, busy: Boolean, error: String?,
    onRequestAccess: (AudioFileDeletionItem) -> Unit, onConfirm: () -> Unit,
    onRecovery: (android.content.IntentSender) -> Unit, onDismiss: () -> Unit, canDismiss: Boolean = !busy,
) {
    val ready = plan?.files.orEmpty().filter { it.access == AudioFileDeleteAccess.Ready }
    AlertDialog(onDismissRequest = { if (canDismiss) onDismiss() },
        title = { Text(if (result == null) "Delete audio files permanently?" else "File deletion results") },
        text = { Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (result == null) {
                if (plan == null) Text(if (busy) "Checking exact files and access…" else "Files could not be checked.")
                else {
                    Text("This permanently deletes the accessible audio files listed below, including imported originals. It cannot be undone.")
                    Text("Book entries, progress and listening history stay. Files shared with an unselected book are kept.", style = MaterialTheme.typography.bodySmall)
                    val originals = ready.count { !it.managed && !it.offlinePackage }
                    val downloads = ready.count { it.managed || it.offlinePackage }
                    Text("${ready.size} ready to delete · $originals imported ${if (originals == 1) "original" else "originals"} · $downloads downloaded ${if (downloads == 1) "file" else "files"}", style = MaterialTheme.typography.titleSmall)
                    if (plan.files.isEmpty()) Text("No local audio files remain for these books.")
                    plan.files.forEach { file -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        HorizontalDivider()
                        Text(file.name, style = MaterialTheme.typography.bodyMedium)
                        Text(when {
                            file.offlinePackage -> "Downloaded offline package"
                            file.managed -> "Downloaded audio"
                            file.uri.startsWith("file:") || file.uri.startsWith("content:") -> "Imported original"
                            else -> "Audio reference"
                        }, style = MaterialTheme.typography.labelMedium, color = Muted)
                        val note = when (file.access) {
                            AudioFileDeleteAccess.Ready -> null
                            AudioFileDeleteAccess.Missing -> "Already missing. No file will be deleted."
                            AudioFileDeleteAccess.NeedsWriteAccess -> "Write access needed. This file will be kept unless access is granted."
                            AudioFileDeleteAccess.NeedsMediaStoreAccess -> "Android access needed. This file will be kept unless access is granted."
                            AudioFileDeleteAccess.Shared -> file.reason ?: "Kept because another book outside this selection uses this file."
                            AudioFileDeleteAccess.Unsupported -> file.reason ?: "This file cannot be deleted through this action."
                        }
                        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
                        if (file.access in setOf(AudioFileDeleteAccess.NeedsWriteAccess, AudioFileDeleteAccess.NeedsMediaStoreAccess)) {
                            TextButton(onClick = { onRequestAccess(file) }, enabled = !busy) { Text("Allow access to ${file.name}") }
                        }
                    } }
                }
            } else {
                val deleted = result.items.count { it.status == AudioFileDeleteStatus.Deleted }
                val kept = result.items.size - deleted
                Text("$deleted audio ${if (deleted == 1) "file" else "files"} deleted. $kept kept or already missing.", style = MaterialTheme.typography.titleSmall)
                Text("Book entries, progress and listening history were kept.", style = MaterialTheme.typography.bodySmall)
                result.items.forEach { outcome -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    HorizontalDivider()
                    Text(outcome.file.name, style = MaterialTheme.typography.bodyMedium)
                    Text(when (outcome.status) {
                        AudioFileDeleteStatus.Deleted -> "Deleted permanently"
                        AudioFileDeleteStatus.Missing -> "Already missing"
                        AudioFileDeleteStatus.NeedsAccess -> outcome.message ?: "Kept. Write access is required."
                        AudioFileDeleteStatus.Shared -> outcome.message ?: "Kept. Shared with an unselected book."
                        AudioFileDeleteStatus.Changed -> outcome.message ?: "Kept. The file changed after your review."
                        AudioFileDeleteStatus.Failed -> outcome.message ?: "Could not delete. File remains linked."
                    }, style = MaterialTheme.typography.bodySmall, color = if (outcome.status == AudioFileDeleteStatus.Failed) MaterialTheme.colorScheme.error else Muted)
                    outcome.recovery?.let { sender -> TextButton(onClick = { onRecovery(sender) }, enabled = !busy) { Text("Allow Android access") } }
                    if (outcome.status == AudioFileDeleteStatus.NeedsAccess && outcome.recovery == null && outcome.file.access in setOf(AudioFileDeleteAccess.Ready, AudioFileDeleteAccess.NeedsWriteAccess, AudioFileDeleteAccess.NeedsMediaStoreAccess)) {
                        TextButton(onClick = { onRequestAccess(outcome.file.copy(access = if (Build.VERSION.SDK_INT >= 30 && Uri.parse(outcome.file.uri).authority == "media") AudioFileDeleteAccess.NeedsMediaStoreAccess else AudioFileDeleteAccess.NeedsWriteAccess)) }, enabled = !busy) {
                            Text("Allow access to ${outcome.file.name}")
                        }
                    }
                } }
            }
        } },
        confirmButton = {
            if (result != null) TextButton(onClick = onDismiss, enabled = !busy) { Text("Done") }
            else TextButton(onClick = onConfirm, enabled = !busy && ready.isNotEmpty(), colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text(if (ready.size == plan?.files?.size) "Delete files permanently" else "Delete accessible files")
            }
        },
        dismissButton = { if (result == null) TextButton(onClick = onDismiss, enabled = canDismiss) { Text("Cancel") } })
}
