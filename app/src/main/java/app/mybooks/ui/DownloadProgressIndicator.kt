package app.mybooks.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/** Material-style wave for active transfers; callers keep paused and waiting states static. */
@Composable internal fun DownloadProgressIndicator(progress: Float?, modifier: Modifier = Modifier) {
    val fraction = progress?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
    val transition = rememberInfiniteTransition(label = "Download wave")
    // Compose animation honors the system animator duration scale, including disabled animations.
    val phase by transition.animateFloat(0f, 1f,
        infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart), label = "Wave phase")
    val colors = MaterialTheme.colorScheme
    Canvas(modifier.fillMaxWidth().height(12.dp).semantics {
        progressBarRangeInfo = fraction?.let { ProgressBarRangeInfo(it, 0f..1f) }
            ?: ProgressBarRangeInfo.Indeterminate
    }) {
        val stroke = 4.dp.toPx()
        val amplitude = 2.dp.toPx()
        val wavelength = 24.dp.toPx()
        val start = if (fraction == null) (phase * .65f * size.width) else 0f
        val end = if (fraction == null) ((phase * .65f + .35f) * size.width) else size.width * fraction
        drawLine(colors.surfaceVariant, androidx.compose.ui.geometry.Offset(0f, center.y),
            androidx.compose.ui.geometry.Offset(size.width, center.y), strokeWidth = stroke, cap = StrokeCap.Round)
        if (end > start) {
            val wave = Path()
            var x = start
            fun y(at: Float) = center.y + amplitude * sin((at / wavelength - phase) * 2 * PI).toFloat()
            wave.moveTo(x, y(x))
            while (x < end) {
                x = (x + 1.dp.toPx()).coerceAtMost(end)
                wave.lineTo(x, y(x))
            }
            drawPath(wave, colors.primary, style = Stroke(stroke, cap = StrokeCap.Round))
        }
    }
}
