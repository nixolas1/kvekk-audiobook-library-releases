package app.mybooks.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mybooks.data.ThemeMode
import app.mybooks.downloads.*
import app.mybooks.sources.libby.LibbyRecoveryStatus
import kotlinx.coroutines.delay

/** Isolated native review surface; no library, account, network or transfer engine access. */
class WorkshopPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (packageName != "app.mybooks.workshopqa") { finish(); return }
        val mode = intent.getStringExtra("theme")?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.LIGHT
        val initial = intent.getIntExtra("stage", 0).coerceIn(0, 5)
        val autoplay = intent.getBooleanExtra("autoplay", true)
        val initialProgress = intent.getFloatExtra("progress", 0f)
        setContent { AppTheme(mode) { WorkshopPreview(initial, initialProgress, autoplay) { finish() } } }
    }
}

@Composable private fun WorkshopPreview(initial: Int, initialProgress: Float, autoplay: Boolean, onCancelPreparation: () -> Unit) {
    var frame by remember { mutableIntStateOf(initial * 90 + if (autoplay || initialProgress < 0f) 0 else 10 + (initialProgress.coerceIn(0f, 1f) * 79).toInt()) }
    var fixedProgress by remember { mutableStateOf(!autoplay) }
    var auto by remember { mutableStateOf(autoplay) }
    var paused by remember { mutableStateOf(false) }
    var cancelled by remember { mutableStateOf(false) }
    val stages = BookWorkStage.entries
    val index = (frame / 90).coerceAtMost(5)
    val tick = frame % 90
    val stage = stages[index]
    val measured = if (fixedProgress) initialProgress.takeIf { it >= 0f }?.coerceIn(0f, 1f)
        else if (tick < 10) null else (tick - 10).toFloat() / 79
    LaunchedEffect(auto, paused, cancelled) {
        if (frame == 0 && autoplay) delay(10_000)
        while (auto && !paused && !cancelled && frame < 539) { delay(100); frame++ }
    }
    val state = when {
        cancelled -> TransferStates.CANCELLED
        paused -> TransferStates.PAUSED
        stage == BookWorkStage.DOWNLOADING -> TransferStates.DOWNLOADING
        stage == BookWorkStage.SAVING -> TransferStates.PUBLISHING
        else -> TransferStates.PROCESSING
    }
    val step = when (stage) {
        BookWorkStage.JOINING -> AudioPreparationStep.JOINING.name
        BookWorkStage.CONVERTING -> AudioPreparationStep.CONVERTING.name
        BookWorkStage.VERIFYING -> AudioPreparationStep.VERIFYING.name
        else -> null
    }
    val converting = stage == BookWorkStage.CONVERTING
    val job = TransferJob(if (converting) "preview-other" else "preview", if (converting) "The night train" else "A book for your next walk",
        if (converting) "audible:preview" else "libby:preview", if (converting) TransferKind.AAXC else TransferKind.LIBBY, state,
        progress = measured ?: 0f, progressKnown = measured != null,
        downloadedBytes = ((measured ?: 0f) * 22_000_000).toLong(), totalBytes = 22_000_000,
        preparationStep = step)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Workshop preview", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { auto = !auto; if (auto) fixedProgress = false }) { Text(if (auto) "Pause preview" else "Play preview") }
            }
            if (stage == BookWorkStage.PREPARING && !cancelled) {
                TextButton(onClick = onCancelPreparation, modifier = Modifier.padding(horizontal = 12.dp)) { Text("Cancel preparation") }
                Box(Modifier.weight(1f)) {
                    val complete = measured?.let { (it * 44).toInt() }
                    LibbyPreparationContent("A book for your next walk", LibbyRecoveryStatus.Preparing(
                        complete?.let { "$it of 44 audio parts prepared" } ?: "Connecting to your loan…", complete, complete?.let { 44 }), {})
                }
            } else Box(Modifier.weight(1f)) {
                DownloadsScreen(listOf(job), emptyList(), onPlay = {}, onDiscover = { cancelled = false },
                    onPause = { paused = true }, onResume = { paused = false }, onCancel = { cancelled = true }, onSelection = { _, _ -> })
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { frame = ((index - 1).coerceAtLeast(0) * 90) + 40; paused = false; cancelled = false }) { Text("Previous") }
                Text("Preview ${index + 1} / 6", style = MaterialTheme.typography.labelMedium)
                TextButton(onClick = { frame = if (index == 5) 0 else (index + 1) * 90 + 40; paused = false; cancelled = false }) { Text(if (index == 5) "Replay" else "Next") }
            }
        }
    }
}
