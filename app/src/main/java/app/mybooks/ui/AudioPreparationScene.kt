package app.mybooks.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

internal enum class BookWorkStage { PREPARING, DOWNLOADING, JOINING, CONVERTING, VERIFYING, SAVING }

/** The Pond Reader. Workload changes scenery; the 7.2-second story never invents progress. */
@Composable internal fun AudioPreparationScene(stage: BookWorkStage, progress: Float?, modifier: Modifier = Modifier,
    animationEnabled: Boolean = true) {
    val workload = progress?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
    val allowed = rememberFrogMotionAllowed()
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value == Lifecycle.State.RESUMED
    val moving = animationEnabled && allowed && resumed && workload != 1f
    val clock = key(stage) {
        if (moving) rememberInfiniteTransition(label = "pond reader").animateFloat(0f, 7.2f,
            animationSpec = infiniteRepeatable(tween(7_200, easing = LinearEasing)), label = "weighted reading cycle")
        else rememberUpdatedState(3.5f)
    }
    Canvas(modifier.fillMaxWidth().height(180.dp).clearAndSetSemantics {}) {
        val factor = minOf(size.width / 320f, size.height / 180f)
        translate((size.width - 320f * factor) / 2, (size.height - 180f * factor) / 2) {
            scale(factor, factor, Offset.Zero) {
                drawPondReader(stage, workload, if (moving) clock.value else 3.5f, moving)
            }
        }
    }
}
