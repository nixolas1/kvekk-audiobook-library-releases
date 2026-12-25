package app.mybooks.ui

import app.mybooks.data.hasAudio

import app.mybooks.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.mybooks.data.Book
import app.mybooks.data.isAudioFile
import app.mybooks.downloads.*
import app.mybooks.playback.AudibleEncryptedPlayback

internal fun activeDownloadPlayableBook(job: TransferJob, book: Book?): Book? {
    if (book == null || !book.hasAudio) return null
    if (book.tracks.any { AudibleEncryptedPlayback.owns(it.uri) } && AudibleEncryptedPlayback.isRevoked(job.id)) return null
    return book
}

internal fun activeDownloadPlayLabel(book: Book): String =
    if (!book.finished && (book.positionMs > 0 || book.trackIndex > 0)) "Continue listening" else "Start listening"

@Composable internal fun DownloadsScreen(
    jobs: List<TransferJob>, books: List<Book>,
    onPlay: (Book) -> Unit, onDiscover: () -> Unit, onPause: (String) -> Unit,
    onResume: (String) -> Unit, onCancel: (String) -> Unit, onSelection: (String, Set<Int>) -> Unit,
    onDeleteDownload: (Book) -> Unit = {}, onChangeCover: (String) -> Unit = {},
    bookActions: @Composable (Book, () -> Unit) -> Unit = { _, _ -> },
    bookStatus: @Composable (Book) -> Unit = {},
    libbyRecoveryUrl: (TransferJob) -> String? = { null }, onOpenLibby: (String) -> Unit = {},
    onLibbyWebDownload: ((TransferJob) -> Unit)? = null, libbyWebPreparing: Set<String> = emptySet(),
) {
    var selecting by remember { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var prompted by rememberSaveable { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(jobs) {
        if (jobs.none { it.id == selecting && it.state == TransferStates.SELECTING_FILES }) selecting = null
        if (selecting == null) jobs.firstOrNull { it.state == TransferStates.SELECTING_FILES && it.id !in prompted }?.let {
            prompted = prompted + it.id; selecting = it.id
        }
    }
    val shown = jobs.filter { it.kind != TransferKind.UPLOAD && it.state != TransferStates.CANCELLED && (it.state != TransferStates.READY || books.any { book -> book.acquisitionId == it.id && book.hasAudio }) }
    // Completed queue history is bounded. The library remains the source of truth for older downloads.
    val shownIds = shown.map { it.id }.toSet()
    val olderDownloads = books.filter { book ->
        book.acquisitionId !in shownIds && book.tracks.any { it.managed || it.offlinePackage }
    }.sortedByDescending { it.addedAt }
    LazyColumn(contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (shown.isEmpty() && olderDownloads.isEmpty()) item {
            Text(stringResource(R.string.ui_no_downloads_c650d0), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.ui_choose_a_book_in_discover_its_download_and_pl_541a9f), Modifier.padding(vertical = 12.dp), color = Muted)
            Button(onClick = onDiscover) { Text(stringResource(R.string.ui_browse_books_21417b)) }
        }
        items(shown, key = { it.id }) { job ->
            val book = books.firstOrNull { it.acquisitionId == job.id }
            if (job.state == TransferStates.READY && book != null) {
                SavedDownloadRow(downloadDisplayTitle(job.title, book.title), book, onPlay, onChangeCover, onDelete = { deleting = book.id }, bookActions = bookActions, bookStatus = bookStatus)
            } else {
                ActiveDownloadRow(job, downloadDisplayTitle(job.title, book?.title),
                    onPause = { onPause(job.id) }, onResume = { onResume(job.id) },
                    onCancel = { onCancel(job.id) }, onChooseFiles = { selecting = job.id },
                    playableBook = activeDownloadPlayableBook(job, book), onPlay = onPlay,
                    libbyUrl = libbyRecoveryUrl(job), onOpenLibby = onOpenLibby,
                    onLibbyWebDownload = onLibbyWebDownload?.let { start -> { start(job) } }, libbyWebPreparing = job.id in libbyWebPreparing)
            }
        }
        items(olderDownloads, key = { "saved:${it.id}" }) { book ->
            SavedDownloadRow(book.title, book, onPlay, onChangeCover, onDelete = { deleting = book.id }, bookActions = bookActions, bookStatus = bookStatus)
        }
    }
    books.firstOrNull { it.id == deleting }?.let { book ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text(stringResource(R.string.ui_delete_downloaded_audio_519bc2)) },
            text = { Text("Delete the downloaded audio for “${book.title}” from this device? Your saved book, listening history, and imported originals will stay.") },
            icon = { Icon(Icons.Rounded.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
            confirmButton = { Button(colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError), onClick = { deleting = null; onDeleteDownload(book) }) { Text(stringResource(R.string.ui_delete_audio_5b7bf7)) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.ui_keep_download_c02246)) } })
    }
    jobs.firstOrNull { it.id == selecting && it.state == TransferStates.SELECTING_FILES }?.let { job ->
        var selected by remember(job.id) { mutableStateOf(job.files.filter { isAudioFile(it.name) }.map { it.index }.toSet()) }
        AlertDialog(onDismissRequest = { selecting = null }, title = { Text(stringResource(R.string.ui_choose_audio_files_1c5df4)) }, text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(job.files, key = { it.index }) { file ->
                    Row(Modifier.fillMaxWidth().clickable { selected = if (file.index in selected) selected - file.index else selected + file.index }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(file.index in selected, onCheckedChange = { selected = if (it) selected + file.index else selected - file.index })
                        Column { Text(file.name, style = MaterialTheme.typography.bodySmall); Text(formatBytes(file.bytes) ?: "Size unknown", color = Muted) }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { onSelection(job.id, selected); selecting = null }, enabled = selected.isNotEmpty()) { Text(stringResource(R.string.ui_download_selected_bca264)) } },
            dismissButton = { TextButton(onClick = { selecting = null }) { Text(stringResource(R.string.ui_back_76900f)) } })
    }
}


/** Fixed trailing controls keep their place as titles wrap or supporting content opens. */
@Composable private fun DownloadRowHeader(
    title: String, status: String, primaryAction: @Composable () -> Unit,
    options: @Composable (() -> Unit) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f).padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(status, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        primaryAction()
        Box {
            var menuOpen by remember { mutableStateOf(false) }
            IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.MoreVert, contentDescription = "Download options for $title", tint = Muted)
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                options { menuOpen = false }
            }
        }
    }
}

@Composable private fun SavedDownloadRow(title: String, book: Book, onPlay: (Book) -> Unit, onChangeCover: (String) -> Unit, onDelete: () -> Unit, bookActions: @Composable (Book, () -> Unit) -> Unit, bookStatus: @Composable (Book) -> Unit) {
    var filesOpen by rememberSaveable(book.id) { mutableStateOf(false) }
    val size = formatBytes(downloadedSizeBytes(book))?.let { "$it on device" } ?: "Size unknown"
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DownloadRowHeader(title, "${stringResource(R.string.ui_ready_to_play_6dbc08)} · $size", primaryAction = {
            FilledIconButton(onClick = { onPlay(book) }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = "Play $title")
            }
        }) { dismiss ->
            bookActions(book, dismiss)
            DropdownMenuItem(text = { Text("Change cover art") }, leadingIcon = { Icon(Icons.Rounded.Image, null) }, onClick = { dismiss(); onChangeCover(book.id) })
            DropdownMenuItem(text = { Text(if (filesOpen) "Hide files" else "Show files (${book.tracks.size})") },
                leadingIcon = { Icon(Icons.Rounded.AudioFile, null) },
                onClick = { dismiss(); filesOpen = !filesOpen })
            if (book.tracks.any { it.managed || it.offlinePackage }) {
                HorizontalDivider()
                DropdownMenuItem(text = { Text(stringResource(R.string.ui_delete_download_15c7d5)) },
                    leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null) }, onClick = { dismiss(); onDelete() })
            }
        }
        ProviderDownloadLabel(book.acquisitionSourceId)
        bookStatus(book)
        if (filesOpen) book.tracks.forEach {
            DownloadFileLine(it.name, formatBytes(it.sizeBytes) ?: "Size unknown")
        }
        HorizontalDivider()
    }
}

@Composable private fun ActiveDownloadRow(
    job: TransferJob, title: String, onPause: () -> Unit, onResume: () -> Unit,
    onCancel: () -> Unit, onChooseFiles: () -> Unit,
    playableBook: Book? = null, onPlay: (Book) -> Unit = {},
    libbyUrl: String? = null, onOpenLibby: (String) -> Unit = {},
    onLibbyWebDownload: (() -> Unit)? = null, libbyWebPreparing: Boolean = false,
) {
    var filesOpen by rememberSaveable(job.id) { mutableStateOf(false) }
    var detailsOpen by rememberSaveable(job.id) { mutableStateOf(false) }
    val files = job.files.filter { job.selectedFiles == null || it.index in job.selectedFiles }
    val running = job.state in TransferStates.active
    val stage = if (job.isStartingTransfer()) "Starting…" else job.pipelineStep()?.takeIf { running }?.let {
        "$it/4 · ${job.bookWorkLabel()}"
    } ?: job.bookWorkLabel()
    val phaseProgress = job.measuredWorkProgress()?.takeIf { it.isFinite() && !job.isStartingTransfer() }
    Surface(
        modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            DownloadRowHeader(title, stage, primaryAction = {
                when (job.state) {
                    TransferStates.SELECTING_FILES -> FilledTonalIconButton(onClick = onChooseFiles, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.PlaylistAddCheck, "Choose files for $title")
                    }
                    TransferStates.WAITING_LIBBY, TransferStates.PAUSED, TransferStates.FAILED, TransferStates.NEEDS_STORAGE -> FilledTonalIconButton(onClick = onResume, enabled = !libbyWebPreparing, modifier = Modifier.size(48.dp)) {
                        Icon(if (job.state == TransferStates.FAILED) Icons.Rounded.Refresh else Icons.Rounded.PlayArrow,
                            if (job.state == TransferStates.FAILED) "Retry $title" else "Resume $title")
                    }
                    else -> FilledTonalIconButton(onClick = onPause, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Pause, "Pause $title")
                    }
                }
            }) { dismiss ->
                if (files.isNotEmpty()) DropdownMenuItem(
                    text = { Text(if (filesOpen) "Hide files" else "Show files (${files.size})") },
                    leadingIcon = { Icon(Icons.Rounded.AudioFile, null) }, onClick = { dismiss(); filesOpen = !filesOpen })
                DropdownMenuItem(text = { Text(if (detailsOpen) "Hide details" else "Show details") },
                    leadingIcon = { Icon(Icons.Rounded.Info, null) }, onClick = { dismiss(); detailsOpen = !detailsOpen })
                DropdownMenuItem(text = { Text(stringResource(R.string.ui_cancel_19766e)) },
                    leadingIcon = { Icon(Icons.Rounded.Close, null) }, onClick = { dismiss(); onCancel() })
            }
            ProviderDownloadLabel(job.originSourceId ?: job.source.substringBefore(':'))
            if (running) DownloadProgressIndicator(
                (if (job.kind == TransferKind.LIBBY) job.pipelineProgress else phaseProgress).takeIf {
                    !job.isStartingTransfer() && (job.progressKnown || job.kind == TransferKind.LIBBY && job.state != TransferStates.RESOLVING)
                })
            val progress = buildList {
                if (running && phaseProgress != null) add(
                    if (job.kind == TransferKind.LIBBY) "${(job.pipelineProgress * 100).toInt()}% overall"
                    else "${(phaseProgress * 100).toInt()}%")
                if (job.totalBytes > 0 && job.state != TransferStates.PROCESSING && !job.isStartingTransfer())
                    add("${formatBytes(job.downloadedBytes) ?: "0 B"} of ${formatBytes(job.totalBytes)}")
                val totalTime = job.estimatedTotalRemainingSeconds.takeIf { running }
                val stepTime = job.estimatedRemainingSeconds.takeIf { running }
                (totalTime ?: stepTime)?.let { seconds ->
                    val duration = if (seconds < 60) "Under 1 min" else "About ${(seconds + 59) / 60} min"
                    val scope = when {
                        totalTime != null -> "total remaining"
                        job.kind in setOf(TransferKind.AAXC, TransferKind.LIBBY) -> "left in this step"
                        else -> "left"
                    }
                    add("$duration $scope")
                }
            }.joinToString(" · ")
            if (progress.isNotEmpty()) Text(progress, color = Muted, style = MaterialTheme.typography.bodySmall)
            if (playableBook != null) {
                Button(
                    onClick = { onPlay(playableBook) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    Icon(Icons.Rounded.PlayArrow, null, Modifier.size(22.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(activeDownloadPlayLabel(playableBook), style = MaterialTheme.typography.titleSmall)
                }
            }
            if (job.kind == TransferKind.LIBBY) {
                Text("${job.libbyDownloadMethod.label} download", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            job.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (job.kind == TransferKind.LIBBY && job.state in setOf(TransferStates.WAITING_LIBBY, TransferStates.FAILED) && libbyUrl != null) {
                onLibbyWebDownload?.takeIf { job.libbyDownloadMethod == app.mybooks.downloads.LibbyDownloadMethod.WEB && job.needsLibbyWebPreparation }?.let { start ->
                    Button(onClick = start, enabled = !libbyWebPreparing, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(if (libbyWebPreparing) "Opening Libby web player…" else "Open web player")
                    }
                }
                TextButton(onClick = { onOpenLibby(libbyUrl) }, enabled = !libbyWebPreparing, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.OpenInNew, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Open in Libby")
                }
            }
            if (job.kind == TransferKind.LIBBY && job.state in setOf(TransferStates.WAITING_LIBBY, TransferStates.FAILED) && libbyUrl == null &&
                (job.libbyDownloadMethod != LibbyDownloadMethod.WEB || job.needsLibbyWebPreparation)) {
                Text("Refresh your loans in Profile → Sources → Libby, then return here.", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            if (job.kind == TransferKind.LIBBY && job.state in setOf(TransferStates.FAILED, TransferStates.PAUSED, TransferStates.WAITING_LIBBY)) {
                Text("To switch methods, cancel this download, change the method in Sources → Libby, then download again.",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            if (detailsOpen) {
                job.progressSummary()?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
                if (job.state == TransferStates.PUBLISHING) Text(
                    if (playableBook != null) "Saving the converted M4B to your folder. You can keep listening while it finishes."
                    else stringResource(R.string.ui_copying_the_audio_into_your_folder_play_appea_ca6c54),
                    color = Muted, style = MaterialTheme.typography.bodySmall,
                )
                job.detail?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
                job.backgroundPreparationNote()?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
            }
            if (filesOpen) files.forEach { DownloadFileLine(it.name, formatBytes(it.bytes) ?: "Size unknown") }
        }
    }
}

@Composable private fun DownloadFileLine(name: String, size: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(name, style = MaterialTheme.typography.bodySmall)
        Text(size, color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable private fun ProviderDownloadLabel(sourceId: String?) {
    val name = when (sourceId) { "kobo" -> "Kobo"; "downpour" -> "Downpour"; else -> return }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SourceLogo(requireNotNull(sourceId), Modifier.size(16.dp))
        Text(name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
