package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.AudiobookApp
import app.mybooks.DistributionChannel
import app.mybooks.downloads.*
import app.mybooks.downloads.audible.NativeAudiblePreference
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.audible.AudibleDownloadInfo
import app.mybooks.sources.audible.AudibleAudioChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException

internal data class DetailDownloadActions(val preparing: Set<String> = emptySet(), val openDownloads: () -> Unit = {},
    val onAudibleDownload: ((CatalogBook, Boolean) -> Unit)? = null,
    val importAudio: (() -> Unit)? = null,
    val chooseDownloadFolder: (() -> Unit)? = null,
    val onPlayBook: ((app.mybooks.data.Book) -> Unit)? = null)
internal val LocalDetailDownloads = staticCompositionLocalOf { DetailDownloadActions() }
internal fun detailDownloadKey(book: CatalogBook): String =
    "${if (book.sourceId in setOf("audible", "audible.owned")) "audible" else book.sourceId}:${book.id}"

/** Active work wins over historical failures/completions for the same recording. */
internal fun audibleDetailTransfer(jobs: List<TransferJob>, asin: String): TransferJob? {
    val matching = jobs.filter { it.kind == TransferKind.AAXC && AudibleAudioChoice.parse(it.source)?.asin == asin && it.state != TransferStates.CANCELLED }
    return matching.firstOrNull { it.state !in TransferStates.terminal } ?: matching.firstOrNull()
}

@Composable internal fun AudibleBookDownloadAction(app: AudiobookApp, offer: CatalogBook, onDownload: () -> Unit) {
    val allowPortableExport = DistributionChannel.allowsAudibleDecrypt
    val preference = NativeAudiblePreference.get(LocalContext.current)
    val enhanced by preference.state.collectAsStateWithLifecycle()
    val effectiveEnhanced = if (allowPortableExport) enhanced else true
    val accounts by app.sources.accounts.collectAsStateWithLifecycle()
    val jobs by app.transfers.jobs.collectAsStateWithLifecycle()
    val signedIn = accounts.any { it.sourceId == "audible" && it.signedIn }
    val confirmedIds by app.sources.audible.confirmedLibraryIds.collectAsStateWithLifecycle()
    val eligible = confirmedIds != null && app.sources.audible.libraryOwnershipConfirmed(offer) && !detailReleaseIsFuture(offer.releaseDate) && !detailReleaseIsFuture(app.sources.audible.confirmedReleaseDate(offer.id))
    val accountScope by produceState<String?>(null, accounts) {
        value = withContext(Dispatchers.IO) { app.sources.audible.widevineAccountScope() }
    }
    val scope = accountScope
    val market = app.sources.audible.confirmedMarket()?.id
    var retry by remember { mutableIntStateOf(0) }
    // Both metadata requests are read-only, format-specific and bound to this account/recording.
    var info by remember(offer.id, signedIn, scope, market, retry, allowPortableExport) { mutableStateOf<Pair<AudibleDownloadInfo?, AudibleDownloadInfo?>?>(null) }
    var loading by remember(offer.id, signedIn, scope, market, retry, allowPortableExport) { mutableStateOf(true) }
    LaunchedEffect(offer.id, signedIn, scope, market, retry, eligible, allowPortableExport) {
        if (!eligible) { info = null; loading = false; return@LaunchedEffect }
        loading = true
        suspend fun fetch(reqEnhanced: Boolean): AudibleDownloadInfo? = try {
            withContext(Dispatchers.IO) {
                app.sources.audible.downloadInfo(offer.id, reqEnhanced, allowAacLc = reqEnhanced && !allowPortableExport)
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { null }
        try {
            info = coroutineScope {
                val protectedAudio = async { fetch(true) }
                val portable = if (allowPortableExport) async { fetch(false) } else null
                protectedAudio.await() to portable?.await()
            }
        } finally { loading = false }
    }
    if (!eligible) return
    val actions = LocalDetailDownloads.current
    AudibleDownloadAction(effectiveEnhanced, loading, info?.first?.estimatedBytes,
        detailDownloadKey(offer) in actions.preparing, audibleDetailTransfer(jobs, offer.id),
        onDownload, actions.openDownloads, { retry++ }, portableBytes = info?.second?.estimatedBytes,
        enhancedAvailable = info?.first?.let { it.codec != null },
        allowPortableExport = allowPortableExport,
        onChoose = { choice -> actions.onAudibleDownload?.invoke(offer, choice) ?: onDownload() })
}

@Composable internal fun DetailDownloadHeading(sourceName: String, downloading: Boolean = true) {
    Text(if (downloading) "Download from $sourceName" else "Get it from $sourceName", style = MaterialTheme.typography.titleMedium)
}

/** Rendering fixture boundary: no accounts, provider requests or transfer writes. */
@Composable internal fun AudibleDownloadAction(
    enhanced: Boolean, loading: Boolean, estimatedBytes: Long?, preparing: Boolean, job: TransferJob?,
    onDownload: () -> Unit, onDownloads: () -> Unit, onRetrySize: () -> Unit,
    portableBytes: Long? = null, enhancedAvailable: Boolean? = true,
    allowPortableExport: Boolean = DistributionChannel.allowsAudibleDecrypt,
    onChoose: (Boolean) -> Unit = { onDownload() },
) {
    var showFormatHelp by remember { mutableStateOf(false) }
    val active = job != null && job.state !in TransferStates.terminal
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DetailDownloadHeading("Audible")
        if (preparing) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Preparing download…", style = MaterialTheme.typography.bodyMedium)
        } else if (job != null) {
            Text(when (job.state) {
                TransferStates.QUEUED -> "Download queued"
                TransferStates.RESOLVING -> "Preparing download…"
                TransferStates.DOWNLOADING -> "Downloading${if (job.progressKnown) " · ${(job.progress * 100).toInt().coerceIn(0, 100)}%" else "…"}"
                TransferStates.PROCESSING -> "Preparing audio…"
                TransferStates.PUBLISHING -> "Saving to library…"
                TransferStates.PAUSED -> "Download paused"
                TransferStates.NEEDS_STORAGE -> "Download needs folder access"
                TransferStates.FAILED -> "Download failed. Open Downloads to retry."
                TransferStates.READY -> "Download complete"
                else -> "Download needs attention"
            }, style = MaterialTheme.typography.bodyMedium)
            if (job.state in TransferStates.active) DownloadProgressIndicator(job.progress.takeIf { job.progressKnown })
        }
        if (active || job?.state == TransferStates.READY) OutlinedButton(onClick = onDownloads, modifier = Modifier.fillMaxWidth()) { Text("Open Downloads") }
        else {
            fun size(bytes: Long?) = when {
                loading -> "Checking size…"
                bytes != null -> formatBytes(bytes) ?: "Size unavailable"
                else -> "Size unavailable"
            }
            if (allowPortableExport) {
                val choices = if (enhanced) listOf(true, false) else listOf(false, true)
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    choices.forEach { protectedAudio ->
                        val label = if (protectedAudio) "Download HQ · ${size(estimatedBytes)}" else "Download M4B · ${size(portableBytes)}"
                        val enabled = !preparing && (!protectedAudio || loading || enhancedAvailable != false)
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            if (protectedAudio == enhanced) Button(onClick = { onChoose(protectedAudio) }, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(label)
                            } else TextButton(onClick = { onChoose(protectedAudio) }, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(label)
                            }
                        }
                    }
                }
            } else {
                val enabled = !preparing && (loading || enhancedAvailable != false)
                Button(onClick = { onChoose(true) }, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Download · ${size(estimatedBytes)}")
                }
            }
            TextButton(onClick = { showFormatHelp = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.HelpOutline, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (allowPortableExport) "About file types and DRM" else "About protected offline audio", style = MaterialTheme.typography.bodySmall)
            }
            if (job != null) TextButton(onClick = onDownloads) { Text("Open Downloads") }
        }
    }
    if (showFormatHelp) AlertDialog(
        onDismissRequest = { showFormatHelp = false },
        title = { Text(if (allowPortableExport) "File types and DRM" else "Protected offline audio") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (allowPortableExport) {
                    Text("HQ is protected audio (DRM). It plays only in Kvekk and cannot be exported or cast. After reinstalling or changing devices, download it again.")
                    Text("M4B is an exportable file, converted after downloading. It can be used in other compatible players.")
                    if (!loading && enhancedAvailable == false) Text("Protected HQ audio is unavailable for this book.")
                } else {
                    Text("Audible downloads stay protected inside Kvekk and cannot be exported or cast. After reinstalling or changing devices, download them again.")
                    if (!loading && enhancedAvailable == false) Text("Protected offline audio is unavailable for this book on this device.")
                }
            }
        },
        confirmButton = { TextButton(onClick = { showFormatHelp = false }) { Text("Got it") } },
    )
}
