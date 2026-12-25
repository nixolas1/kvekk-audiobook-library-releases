package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import java.util.Locale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.playback.BookPreviewPlayer
import app.mybooks.playback.PlaybackConnection

internal val LocalBookPreviews = staticCompositionLocalOf<BookPreviewPlayer?> { null }
private val LocalPreviewOwner = staticCompositionLocalOf<Any?> { null }

/** One host owns every detail sample; normal audiobook playback remains a separate session. */
@Composable internal fun BookPreviewHost(playback: PlaybackConnection, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val previews = remember(playback) { BookPreviewPlayer(context, playback::pause) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val main by playback.stable.collectAsStateWithLifecycle()
    LaunchedEffect(main.playing, main.loading) { if (main.playing || main.loading) previews.stop() }
    DisposableEffect(previews, lifecycle) {
        previews.setForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) previews.setForeground(false)
            if (event == Lifecycle.Event.ON_RESUME) previews.setForeground(true)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); previews.release() }
    }
    CompositionLocalProvider(LocalBookPreviews provides previews, content = content)
}

/** Retained parent details regain permission to play, but their prior sample never restarts. */
@Composable internal fun BookPreviewScope(content: @Composable () -> Unit) {
    val previews = LocalBookPreviews.current
    val owner = remember { Any() }
    DisposableEffect(previews, owner) {
        previews?.enter(owner)
        onDispose { previews?.leave(owner) }
    }
    CompositionLocalProvider(LocalPreviewOwner provides owner, content = content)
}

@Composable internal fun BookPreviewAction(recordingKey: String, url: String, title: String = "", author: String = "", coverUrl: String? = null, book: app.mybooks.sources.CatalogBook? = null, modifier: Modifier = Modifier) {
    val previews = LocalBookPreviews.current ?: return
    val owner = LocalPreviewOwner.current ?: return
    val state by previews.state.collectAsStateWithLifecycle()
    val selected = state.recordingKey == recordingKey
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val status = when {
            selected && state.loading -> "Loading sample"
            selected && state.playing -> "Playing sample"
            selected && state.paused -> "Paused sample"
            selected && state.error != null -> "Sample unavailable"
            else -> "Sample stopped"
        }
        OutlinedButton(onClick = { previews.toggle(owner, recordingKey, url, title, author, coverUrl, book) }, modifier = Modifier.semantics { stateDescription = status }) {
            if (selected && state.loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Icon(if (selected && state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null)
            Spacer(Modifier.width(6.dp))
            val label = when {
                selected && state.loading -> "Cancel sample"
                selected && state.playing -> "Pause sample"
                selected && state.paused -> "Resume sample"
                selected && state.error != null -> "Retry sample"
                else -> "Play sample"
            }
            val remaining = previewRemainingTime(state.durationMs, state.positionMs).takeIf { selected && (state.playing || state.paused) }
            Text(if (remaining == null) label else "$label · $remaining")
        }
        if (selected) state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
}

/** Only the sample player's measured duration participates in the countdown. */
internal fun previewRemainingTime(durationMs: Long, positionMs: Long): String? {
    if (durationMs <= 0) return null
    val seconds = ((durationMs - positionMs.coerceAtLeast(0)).coerceAtLeast(0) + 999) / 1_000
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
