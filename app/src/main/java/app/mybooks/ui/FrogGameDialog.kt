package app.mybooks.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.mybooks.R
import kotlin.math.abs
import kotlin.math.sin

@Composable internal fun FrogGameDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val portrait = remember(context) {
        FrogAvatarStore(context).read().takeUnless { it == FrogAvatar.original }?.let { FrogPortrait(it) }
    }
    val game = remember { FrogGameState() }
    var revision by remember { mutableIntStateOf(0) }
    fun update(action: () -> Unit) { action(); revision++ }
    val lifecycle = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value
    val motion = rememberFrogMotionAllowed()
    LaunchedEffect(lifecycle) { if (lifecycle != Lifecycle.State.RESUMED) update { game.pause() } }
    val status = remember(revision) { game.status }
    LaunchedEffect(status, lifecycle, motion) {
        if (status == FrogRun.RUNNING && lifecycle == Lifecycle.State.RESUMED) {
            var previous = 0L
            while (game.status == FrogRun.RUNNING) withFrameNanos { now ->
                if (previous != 0L) game.advance((now - previous) / 1_000_000_000f, motion)
                previous = now
                revision++
            }
        }
    }
    DisposableEffect(Unit) { onDispose { game.pause() } }
    val jump = stringResource(R.string.frog_game_jump)
    val highJump = stringResource(R.string.frog_game_high_jump)
    val arena = stringResource(R.string.frog_game_arena)
    val hint = when (status) {
        FrogRun.READY -> stringResource(R.string.frog_game_instruction)
        FrogRun.PAUSED -> stringResource(R.string.frog_game_paused)
        FrogRun.ENDED -> stringResource(R.string.frog_game_ended)
        FrogRun.RUNNING -> ""
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val scheme = MaterialTheme.colorScheme
    val frog = storyFrogPalette()
    val artwork = frogGameArtwork()
    val dark = scheme.background.luminance() < .2f
    val woodland = remember(dark) { if (dark) WoodlandColors(Color(0xFF32443A), Color(0xFF647357), Color(0xFF4A3E2B), Color(0xFFA87848), Color(0xFFD49B72))
        else WoodlandColors(Color(0xFFDBE2CB), Color(0xFFA4B18A), Color(0xFFE0CB9F), Color(0xFF79513D), Color(0xFFB65C3B)) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        SheetSystemBars()
        Surface(color = scheme.background, modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                Canvas(Modifier.fillMaxSize().focusRequester(focus).onKeyEvent { event ->
                    if (event.key == Key.Spacebar || event.key == Key.DirectionUp) {
                        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) update { game.arenaPress() }
                        else if (event.type == KeyEventType.KeyUp) update { game.release() }
                        true
                    } else false
                }.focusable().semantics {
                    contentDescription = arena
                    stateDescription = if (hint.isNotEmpty()) hint else "${game.score} points"
                    role = Role.Button
                    onClick(jump) { update { game.arenaHop(false) }; true }
                    onLongClick(highJump) { update { game.arenaHop(true) }; true }
                    customActions = listOf(CustomAccessibilityAction(highJump) { update { game.arenaHop(true) }; true })
                }.pointerInput(game) {
                    detectTapGestures(onPress = {
                        update { game.arenaPress() }
                        try { tryAwaitRelease() } finally { update { game.release() } }
                    })
                }) {
                    revision // Observe frame ticks inside drawing as well as composition.
                    drawWoodland(game, woodland, frog, motion, artwork, portrait)
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (game.score == 1) stringResource(R.string.frog_game_point) else stringResource(R.string.frog_game_score, game.score), style = MaterialTheme.typography.titleMedium,
                        color = scheme.onBackground, modifier = Modifier.weight(1f).padding(start = 8.dp))
                    TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.frog_game_close)) }
                }
                if (hint.isNotEmpty()) {
                    Column(Modifier.align(Alignment.Center).padding(horizontal = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (status == FrogRun.READY) stringResource(R.string.frog_game_invitation) else hint, style = MaterialTheme.typography.headlineSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            color = scheme.onBackground)
                        if (status == FrogRun.READY) Text(stringResource(R.string.frog_game_hold_hint), Modifier.padding(top = 12.dp),
                            style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                        if (status == FrogRun.ENDED) Text(stringResource(R.string.frog_game_retry), Modifier.padding(top = 12.dp),
                            style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                    }
                }
                if (!motion) Text(stringResource(R.string.frog_game_motion_note), Modifier.align(Alignment.BottomCenter).padding(20.dp),
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
    }
}

private data class WoodlandColors(val far: Color, val leaves: Color, val soil: Color, val wood: Color, val mushroom: Color)

private fun DrawScope.drawWoodland(game: FrogGameState, colors: WoodlandColors, frog: StoryFrogPalette, motion: Boolean,
    artwork: FrogGameArtwork, portrait: FrogPortrait?) {
    val ground = size.height * .81f
    val drift = if (motion) game.distance * size.width else 0f
    // Clustered foliage varies in height and frames a clear central jump corridor.
    val treePalette = frog.copy(body = colors.leaves, ink = colors.wood, foliage = colors.leaves, wood = colors.wood)
    // Wrap the entire authored five-tree motif, retaining padded neighbors at both edges.
    val treeCycle = size.width * 1.6f
    val distantDrift = drift * .06f % treeCycle
    for (tile in -1..2) {
        val tileOffset = tile * treeCycle - distantDrift
        listOf(.10f to .26f, .54f to .20f, .91f to .31f).forEach { (x, height) ->
            drawWoodlandTree(Offset(size.width * x + tileOffset, ground - size.height * .025f),
                size.height * height, treePalette, .25f)
        }
        drawWoodlandTree(Offset(-size.width * .10f + tileOffset, ground), size.height * .43f, treePalette, .34f)
        drawWoodlandTree(Offset(size.width * 1.10f + tileOffset, ground + size.height * .025f), size.height * .38f, treePalette, .31f)
    }
    val hill = Path().apply {
        moveTo(0f, ground - size.height * .055f)
        cubicTo(size.width * .3f, ground - size.height * .12f, size.width * .65f, ground - size.height * .01f, size.width, ground - size.height * .06f)
        lineTo(size.width, size.height); lineTo(0f, size.height); close()
    }
    drawPath(hill, colors.leaves.copy(alpha = .42f))
    drawRect(colors.soil, Offset(0f, ground), Size(size.width, size.height - ground))
    drawLine(colors.leaves, Offset(0f, ground), Offset(size.width, ground), 5.dp.toPx())
    val spacing = size.width / 12f
    // Heights and flowers repeat every three blades, so wrap the complete motif.
    val groundOffset = drift * .45f % (spacing * 3f)
    for (i in -1..16) {
        val motifIndex = (i % 3 + 3) % 3
        val x = i * spacing - groundOffset
        val y = ground + size.height * (.045f + motifIndex * .035f)
        drawLine(colors.leaves, Offset(x, y), Offset(x - 3.dp.toPx(), y - 8.dp.toPx()), 2.dp.toPx())
        if (motifIndex == 0) {
            drawCircle(colors.mushroom.copy(alpha = .7f), 3.dp.toPx(), Offset(x - 3.dp.toPx(), y - 10.dp.toPx()))
            drawCircle(frog.belly, 1.dp.toPx(), Offset(x - 3.dp.toPx(), y - 10.dp.toPx()))
        }
    }
    game.obstacles.forEach { obstacle ->
        val x = obstacle.x * size.width
        val width = obstacle.width * size.width
        val height = obstacle.height * size.height
        if (obstacle.kind == FrogHazard.LOG) {
            drawRoundRect(colors.wood, Offset(x, ground - height), Size(width, height), CornerRadius(height * .22f))
            drawOval(frog.accent, Offset(x + width * .65f, ground - height * .9f), Size(width * .3f, height * .8f))
            drawOval(colors.wood, Offset(x + width * .73f, ground - height * .72f), Size(width * .14f, height * .43f))
            drawRoundRect(colors.leaves, Offset(x + width * .08f, ground - height), Size(width * .58f, height * .18f), CornerRadius(3.dp.toPx()))
        } else if (obstacle.kind == FrogHazard.MUSHROOM) {
            // Cap and stem stay within the exact simulated hazard footprint.
            drawRoundRect(frog.belly, Offset(x + width * .3f, ground - height * .8f), Size(width * .4f, height * .8f), CornerRadius(width * .1f))
            val cap = Path().apply {
                moveTo(x, ground - height * .55f)
                cubicTo(x, ground - height * 1.15f, x + width, ground - height * 1.15f, x + width, ground - height * .55f)
                close()
            }
            drawPath(cap, colors.mushroom)
            drawCircle(frog.belly, width * .08f, Offset(x + width * .35f, ground - height * .79f))
            drawCircle(frog.belly, width * .06f, Offset(x + width * .7f, ground - height * .72f))
        } else {
            drawGameToken(obstacle, Offset(x, ground - (obstacle.bottom + obstacle.height) * size.height),
                Size(width, height), artwork, frog, colors.wood, colors.leaves)
        }
    }
    game.flies.filterNot { it.caught }.forEach { fly ->
        val center = Offset(fly.x * size.width, ground - frogFlyHeight(fly, game.elapsed, motion) * size.height)
        val wingHeight = if (motion) (2f + 5f * abs(sin(game.elapsed * 44f + fly.height * 17f))).dp.toPx() else 5.dp.toPx()
        drawOval(frog.belly, center + Offset(-8.dp.toPx(), -wingHeight), Size(8.dp.toPx(), wingHeight))
        drawOval(frog.belly, center + Offset(0f, -wingHeight), Size(8.dp.toPx(), wingHeight))
        drawOval(colors.wood, center - Offset(3.dp.toPx(), 2.dp.toPx()), Size(6.dp.toPx(), 5.dp.toPx()))
        drawLine(colors.wood, center, center + Offset(5.dp.toPx(), -8.dp.toPx()), 1.dp.toPx())
        // One small pip per awarded point keeps the faster flies' reward visible.
        repeat(fly.points) { point -> drawCircle(frog.accent, 1.5.dp.toPx(),
            center + Offset((point - (fly.points - 1) / 2f) * 4.dp.toPx(), 7.dp.toPx())) }
    }
    val width = size.width * .16f
    val origin = Offset(size.width * .12f, ground - width - game.height * size.height)
    val airborne = game.height > .002f
    val stretch = if (!motion) 1f else if (airborne) 1.05f else 1f - .045f * abs(sin(game.distance * 30f))
    withTransform({ scale(1f / stretch, stretch, Offset(origin.x + width / 2, origin.y + width)) }) {
        if (game.score >= 100) drawGamePainter(artwork.logo, origin, Size(width, width), colors.wood)
        else if (portrait != null) portrait.draw(this, origin + Offset(width / 2, width), width)
        else drawStoryFrog(origin, width, frog, if (airborne) StoryFrogPose.Hopping else StoryFrogPose.Sitting,
            jumpProgress = (game.height / .35f).coerceIn(0f, 1f), headphones = true)
    }
    game.capture?.let { capture ->
        // Muzzle coordinates belong to each authored asset, then follow its existing squash/stretch.
        val mouthLocal = when {
            game.score >= 100 -> Offset(.86f, .32f)
            portrait != null -> Offset(.5f, .72f)
            else -> Offset(.91f, .44f)
        }
        val pivot = origin + Offset(width / 2f, width)
        val unscaledMouth = origin + Offset(width * mouthLocal.x, width * mouthLocal.y)
        val mouth = pivot + Offset((unscaledMouth.x - pivot.x) / stretch, (unscaledMouth.y - pivot.y) * stretch)
        val target = Offset(capture.x * size.width, ground - capture.height * size.height)
        val reach = if (motion) sin((1f - capture.remaining / .20f) * kotlin.math.PI.toFloat()).coerceAtLeast(0f) else 1f
        val tip = mouth + (target - mouth) * reach
        drawLine(frog.cheek, mouth, tip, 3.dp.toPx(), cap = StrokeCap.Round)
        drawCircle(frog.cheek, 2.dp.toPx(), tip)
    }
}
