package app.mybooks.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** A solid play triangle unfolds into pause bars; state always comes from playback. */
@Composable
internal fun PlaybackToggleIcon(playing: Boolean, modifier: Modifier = Modifier, loading: Boolean = false) {
    if (loading) {
        CircularProgressIndicator(modifier.semantics { contentDescription = "Cancel loading" }, color = LocalContentColor.current, strokeWidth = 3.dp)
        return
    }
    val progress by animateFloatAsState(if (playing) 1f else 0f, tween(220), label = "Playback icon")
    val color = LocalContentColor.current
    Canvas(modifier.semantics { contentDescription = if (playing) "Pause" else "Play" }) {
        val path = Path()
        fun piece(play: FloatArray, pause: FloatArray) {
            for (point in 0..3) {
                val index = point * 2
                val x = (play[index] + (pause[index] - play[index]) * progress) * size.width / 24f
                val y = (play[index + 1] + (pause[index + 1] - play[index + 1]) * progress) * size.height / 24f
                if (point == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
        }
        if (progress == 0f) {
            // Separate antialiased pieces leave a hairline at their shared edge.
            // The settled play glyph has no internal edge at all.
            path.moveTo(7f * size.width / 24f, 5f * size.height / 24f)
            path.lineTo(19f * size.width / 24f, 12f * size.height / 24f)
            path.lineTo(7f * size.width / 24f, 19f * size.height / 24f)
            path.close()
        } else {
            piece(floatArrayOf(7f, 5f, 12f, 7.92f, 12f, 16.08f, 7f, 19f), floatArrayOf(6f, 5f, 10f, 5f, 10f, 19f, 6f, 19f))
            piece(floatArrayOf(12f, 7.92f, 19f, 12f, 19f, 12f, 12f, 16.08f), floatArrayOf(14f, 5f, 18f, 5f, 18f, 19f, 14f, 19f))
        }
        drawPath(path, color)
    }
}

/** Retargeting keeps rapid taps moving in the same direction without delaying any seek. */
@Composable
internal fun rememberSeekRotation(back: Boolean): Pair<State<Float>, () -> Unit> {
    var turns by remember { mutableIntStateOf(0) }
    val rotation = animateFloatAsState(
        turns * if (back) -360f else 360f,
        tween(420, easing = FastOutSlowInEasing), label = "Seek rotation",
    )
    return rotation to { turns++ }
}

@Composable
internal fun ChapterSkipButton(back: Boolean, description: String, buttonSize: Dp, iconSize: Dp, enabled: Boolean = true, onClick: () -> Unit) {
    var taps by remember { mutableIntStateOf(0) }
    val nudge = remember { Animatable(0f) }
    LaunchedEffect(taps) {
        if (taps > 0) nudge.animateTo(0f, keyframes {
            durationMillis = 240
            1f at 85 using FastOutSlowInEasing
            0f at 240 using FastOutSlowInEasing
        })
    }
    IconButton(onClick = { onClick(); taps++ }, modifier = Modifier.size(buttonSize), enabled = enabled) {
        Icon(if (back) Icons.Rounded.SkipPrevious else Icons.Rounded.SkipNext, description,
            Modifier.size(iconSize).graphicsLayer {
                translationX = (if (back) -4f else 4f) * density * nudge.value
            })
    }
}

/** A selection gets one entrance; closing and reopening the same selection does not spend another. */
internal class PlayerEntranceGate {
    private var selected: String? = null
    private var generation = 0
    private var consumed = -1
    fun select(bookId: String?): Int {
        if (selected != bookId) { selected = bookId; generation++ }
        return generation
    }
    fun pending(token: Int): Boolean = consumed != token
    fun consume(token: Int) { consumed = token }
}

internal enum class PlayerCoverEntrance { SCALE, FADE, LIFT }
/** Instrumentation may compare native variants without exposing a listener preference. */
internal object PlayerMotionPreview { var variant = PlayerCoverEntrance.LIFT }

/** Artwork fills out early while the sheet keeps following the finger. */
internal fun playerArtworkExpansion(expansion: Float): Float =
    LinearOutSlowInEasing.transform(expansion.coerceIn(0f, 1f))

internal fun playerExpandedContentAlpha(expansion: Float): Float =
    ((expansion - .78f) / .22f).coerceIn(0f, 1f)

internal fun playerCompactContentAlpha(expansion: Float, coverRightTravel: Float = 300f, titleGap: Float = 12f): Float =
    (1f - playerArtworkExpansion(expansion) * coverRightTravel.coerceAtLeast(0f) / titleGap.coerceAtLeast(1f)).coerceIn(0f, 1f)

internal class PlayerEntranceMotion(val animate: Boolean = false, val variant: PlayerCoverEntrance = PlayerCoverEntrance.LIFT, val progress: (() -> Float)? = null) {
    var miniBounds by mutableStateOf<Rect?>(null)
    var fullBounds by mutableStateOf<Rect?>(null)
    var sheetTravel by mutableFloatStateOf(0f)
    val sheetOffset get() = (1f - (progress?.invoke() ?: 1f)) * sheetTravel
    val controls = Animatable(if (animate) 0f else 340f)
    val cover = Animatable(if (animate) 0f else 340f)
    fun phase(value: Float, start: Float, end: Float): Float =
        androidx.compose.animation.core.LinearOutSlowInEasing.transform(((value - start) / (end - start)).coerceIn(0f, 1f))
}

internal fun Modifier.playerTitleEntrance(motion: PlayerEntranceMotion) = graphicsLayer {
    alpha = motion.progress?.invoke()?.let { playerExpandedContentAlpha(it) } ?: motion.phase(motion.controls.value, 0f, 140f)
}
internal fun Modifier.playerTimeEntrance(motion: PlayerEntranceMotion) = graphicsLayer {
    alpha = if (motion.progress != null) 1f else motion.phase(motion.controls.value, 80f, 260f)
}
internal fun Modifier.playerSideEntrance(motion: PlayerEntranceMotion, left: Boolean) = graphicsLayer {
    val progress = if (motion.progress != null) 1f else motion.phase(motion.controls.value, 80f, 320f)
    alpha = progress
    translationX = (if (left) 10f else -10f) * density * (1f - progress)
}
internal fun Modifier.playerCoverEntrance(motion: PlayerEntranceMotion): Modifier = this.graphicsLayer {
    val progress = motion.progress?.invoke()
    val mini = motion.miniBounds
    val full = motion.fullBounds
    if (progress != null && mini != null && full != null && full.height > 0f) {
        val artworkExpansion = playerArtworkExpansion(progress)
        val scale = mini.height / full.height + (1f - mini.height / full.height) * artworkExpansion
        transformOrigin = TransformOrigin(0f, 0f)
        scaleX = scale; scaleY = scale
        translationX = (mini.left - full.left) * (1f - artworkExpansion)
        translationY = (mini.top - full.top) * (1f - progress) - motion.sheetOffset
    } else if (progress == null) {
        val phase = motion.phase(motion.cover.value, 60f, 340f)
        alpha = phase
        translationY = 16f * density * (1f - phase)
    }
}

internal fun Modifier.playerControlsEntrance(motion: PlayerEntranceMotion): Modifier = this
    .then(if (motion.progress?.invoke()?.let { it < .95f } == true) Modifier.clearAndSetSemantics {} else Modifier)
    .pointerInput(motion) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (motion.progress?.invoke()?.let { it < .95f } == true) event.changes.forEach { if (it.pressed && !it.previousPressed) it.consume() }
            }
        }
    }.graphicsLayer {
        motion.progress?.let { alpha = playerExpandedContentAlpha(it()) }
    }
