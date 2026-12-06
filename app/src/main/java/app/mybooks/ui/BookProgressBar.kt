package app.mybooks.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

/** The same full-book progress strip is used by the player and library covers. */
@Composable internal fun BoxScope.BookProgressBar(lengths: List<Long?>, trackIndex: Int, position: State<Long>, opacity: Float = 1f) {
    val clock = bookClock(lengths, trackIndex, position.value)
    if (clock.totalMs != null && clock.totalMs > 0 && clock.elapsedMs != null) {
        BookProgressBar((clock.elapsedMs.toFloat() / clock.totalMs).coerceIn(0f, 1f), opacity)
    }
}

@Composable internal fun BoxScope.BookProgressBar(fraction: Float, opacity: Float = 1f) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(8.dp).graphicsLayer { alpha = opacity }
        .background(Color.Black.copy(alpha = .32f)).semantics {
            contentDescription = "Full book progress"
            progressBarRangeInfo = ProgressBarRangeInfo(fraction.coerceIn(0f, 1f), 0f..1f)
        }) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(colors.primary.copy(alpha = .82f)))
    }
}
