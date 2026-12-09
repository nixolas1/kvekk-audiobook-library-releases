package app.mybooks.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import kotlinx.coroutines.CoroutineScope
import kotlin.math.abs
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Size
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Distance and velocity are evaluated separately so a small accidental movement stays open. */
internal fun shouldDismissPlayerSheet(offset: Float, height: Float, velocity: Float): Boolean =
    offset > height * .22f || (offset > height * .035f && velocity > 1100f)

/** Both surfaces read this snapshot, so the final overlay frame and mini-player swap together. */
@Stable
internal class PlayerSheetState {
    val expansion = mutableFloatStateOf(0f)
    val visible get() = expansion.floatValue > 0f
    var travel by mutableFloatStateOf(1f)
    var dragging by mutableStateOf(false)
        private set
    private var settling: Job? = null
    private var target: Float? = null

    fun beginDrag() {
        settling?.cancel()
        target = null
        dragging = true
    }

    fun dragBy(delta: Float): Float {
        if (!dragging) beginDrag()
        val previous = expansion.floatValue
        expansion.floatValue = (previous - delta / travel).coerceIn(0f, 1f)
        return (previous - expansion.floatValue) * travel
    }

    fun settle(scope: CoroutineScope, destination: Float) {
        dragging = false
        if (target == destination && settling?.isActive == true) return
        if (expansion.floatValue == destination && settling?.isActive != true) return
        settling?.cancel()
        target = destination
        settling = scope.launch {
            Animatable(expansion.floatValue).animateTo(destination,
                tween(durationMillis = 300, easing = LinearOutSlowInEasing)) { expansion.floatValue = value.coerceIn(0f, 1f) }
        }
    }
}

internal fun shouldExpandPlayerSheet(expansion: Float, velocity: Float): Boolean =
    expansion > .22f || (expansion > .035f && velocity < -1100f)

/** The original mini-row stays mounted while its upward gesture grows the same sheet. */
internal fun Modifier.playerMiniSheetDrag(state: PlayerSheetState, onExpand: () -> Unit): Modifier = composed {
    val scope = rememberCoroutineScope()
    val expand = rememberUpdatedState(onExpand)
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Modifier.onGloballyPositioned { coordinates = it }.pointerInput(state) {
        fun root(position: Offset) = coordinates?.localToRoot(position) ?: position
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, root(down.position))
            var accepted = false
            var initialDelta = 0f
            val start = awaitTouchSlopOrCancellation(down.id) { change, beyondSlop ->
                accepted = beyondSlop.y < 0f && abs(beyondSlop.y) > abs(beyondSlop.x)
                initialDelta = beyondSlop.y
                change.consume()
            }
            if (start != null && accepted) {
                state.beginDrag()
                state.dragBy(initialDelta)
                var previous = root(start.position)
                tracker.addPosition(start.uptimeMillis, previous)
                try {
                    val released = drag(start.id) { change ->
                        val position = root(change.position)
                        tracker.addPosition(change.uptimeMillis, position)
                        state.dragBy(position.y - previous.y)
                        previous = position
                        change.consume()
                    }
                    val velocity = if (released) tracker.calculateVelocity().y else 0f
                    if (released && shouldExpandPlayerSheet(state.expansion.floatValue, velocity)) {
                        state.settle(scope, 1f)
                        expand.value()
                    } else state.settle(scope, 0f)
                } finally {
                    if (state.dragging) state.settle(scope, 0f)
                }
            }
        }
    }
}

/** Fullscreen at rest; Library stays mounted underneath throughout the gesture. */
@Composable
internal fun PlayerSheet(open: Boolean, onClose: () -> Unit,
    miniBounds: androidx.compose.ui.geometry.Rect?, miniContainerBounds: androidx.compose.ui.geometry.Rect? = null, bottomNavigation: @Composable () -> Unit = {}, compactContent: @Composable () -> Unit = {}, artworkTint: Color? = null, artworkGradientEnabled: Boolean = true, state: PlayerSheetState = remember { PlayerSheetState() }, content: @Composable (PlayerEntranceMotion, Modifier) -> Unit) {
    var expansion by state.expansion
    val scope = rememberCoroutineScope()
    val close = rememberUpdatedState(onClose)
    val requestedOpen = rememberUpdatedState(open)
    val motion = remember { PlayerEntranceMotion(progress = { expansion }) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = with(LocalDensity.current) { maxHeight.toPx() }
        motion.miniBounds = miniBounds
        val travel = miniContainerBounds?.top?.coerceIn(1f, height) ?: height
        val collapse = 1f - expansion
        motion.sheetTravel = travel
        state.travel = travel
        val visibleHeight = height + ((miniContainerBounds?.height ?: 0f) - height) * collapse
        val sheetColor = lerp(MaterialTheme.colorScheme.background, MaterialTheme.colorScheme.miniPlayerContainer, collapse)
        // Keep the moving sheet opaque. Its compact row travels with the same top edge,
        // rather than revealing a stationary duplicate through a transparent cutout.
        val background = MaterialTheme.colorScheme.background
        // Freeze the sampled hue for this journey so a late image callback cannot
        // replace the sheet color halfway through a swipe.
        val journeyTint = remember(open || state.visible) { artworkTint }
        val tint = journeyTint ?: MaterialTheme.colorScheme.primary
        val topColor = if (!artworkGradientEnabled || background == Color.Black) sheetColor else
            lerp(sheetColor, tint, .38f * expansion)
        val sheetBrush = Brush.verticalGradient(listOf(topColor, sheetColor), endY = height * .8f)
        fun settle(target: Float) = state.settle(scope, target)
        fun drag(delta: Float) = state.dragBy(delta)
        fun release(velocity: Float) {
            if (!requestedOpen.value || shouldDismissPlayerSheet((1f - expansion) * height, height, velocity)) {
                close.value()
                settle(0f)
            }
            else settle(1f)
        }
        LaunchedEffect(open) { if (!state.dragging) settle(if (open) 1f else 0f) }
        val covering = open || expansion > 0f
        if (covering) {
            BackHandler(enabled = open) { close.value() }
            val nested = remember(height, travel) { object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                    if (source == NestedScrollSource.UserInput && available.y < 0 && expansion < 1f)
                        Offset(0f, drag(available.y)) else Offset.Zero
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                    if (source == NestedScrollSource.UserInput && available.y > 0) Offset(0f, drag(available.y)) else Offset.Zero
                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (expansion < 1f) { release(available.y); return available }
                    return Velocity.Zero
                }
            } }
            val handle = Modifier.composed {
                var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
                Modifier.onGloballyPositioned { coordinates = it }.pointerInput(height, travel) {
                    val tracker = VelocityTracker()
                    var previousY = 0f
                    fun root(position: Offset) = coordinates?.localToRoot(position) ?: position
                    detectVerticalDragGestures(
                        onDragStart = { position ->
                            state.beginDrag(); tracker.resetTracking(); previousY = root(position).y
                        },
                        onDragEnd = { release(tracker.calculateVelocity().y) },
                        onDragCancel = { settle(if (requestedOpen.value) 1f else 0f) },
                    ) { change, _ ->
                        // The handle moves with the sheet (and the cover scales). Measure in
                        // the stationary root so that translation never subtracts finger travel.
                        val point = root(change.position)
                        tracker.addPosition(change.uptimeMillis, point)
                        change.consume()
                        drag(point.y - previousY)
                        previousY = point.y
                    }
                }
            }
            Box(Modifier.fillMaxSize().testTag("player-sheet").graphicsLayer {
                translationY = motion.sheetOffset
            }.drawWithContent {
                clipRect(bottom = visibleHeight) {
                    drawRect(sheetBrush, size = Size(size.width, visibleHeight))
                    this@drawWithContent.drawContent()
                }
            }.nestedScroll(nested)) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                    val compactAlpha = playerCompactContentAlpha(expansion,
                        motion.fullBounds?.let { full -> motion.miniBounds?.let { full.right - it.right } } ?: 300f,
                        with(LocalDensity.current) { 12.dp.toPx() })
                    if (compactAlpha > 0f) Box(Modifier.fillMaxWidth().graphicsLayer {
                        alpha = compactAlpha
                    }.clearAndSetSemantics {}.then(handle)) { compactContent() }
                    Box(Modifier.safeDrawingPadding()) { content(motion, handle) }
                }
            }
            // The tab bar has its own shorter journey, synchronized to the sheet's exact
            // position. Keep it above the sheet so it peeks up throughout the collapse.
            var navigationHeight by remember { mutableIntStateOf(0) }
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .onSizeChanged { navigationHeight = it.height }
                .testTag("player-navigation-peek")
                .graphicsLayer { translationY = navigationHeight * expansion }
                .clearAndSetSemantics {}
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }) { bottomNavigation() }
        }
    }
}
