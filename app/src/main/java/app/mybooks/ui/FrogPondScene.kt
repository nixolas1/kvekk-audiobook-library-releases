package app.mybooks.ui

import android.widget.Toast
import app.mybooks.R
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Interactive woodland pond, with quiet night fireflies and gently floating pond frogs. */
@Suppress("UNUSED_PARAMETER")
@Composable internal fun FrogPondScene(modifier: Modifier = Modifier, scrollOffset: Int = 0,
    avatar: FrogAvatar = FrogAvatar.original) {
    val companion = remember(avatar) { if (avatar == FrogAvatar.original) null else FrogPortrait(avatar) }
    val p = storyFrogPalette()
    val dark = MaterialTheme.colorScheme.isDark
    val brand = if (dark) p.accent else MaterialTheme.colorScheme.primary
    val walnut = if (MaterialTheme.colorScheme.isDark) Color(0xFF9C7953) else Color(0xFF38281F)
    val logo = painterResource(R.drawable.ic_kvekk)
    val rockColor = p.ink.copy(alpha = .55f).compositeOver(p.body.copy(alpha = .4f).compositeOver(MaterialTheme.colorScheme.background))
    val motion = rememberFrogMotionAllowed()
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value == Lifecycle.State.RESUMED
    val view = LocalView.current
    val uri = LocalUriHandler.current
    val context = LocalContext.current
    var visible by remember { mutableStateOf(false) }
    val active = visible && resumed
    var action by remember { mutableStateOf<String?>(null) }
    var frog by remember { mutableIntStateOf(0) }
    var serial by remember { mutableIntStateOf(0) }
    // 0 = shore/hanging, 1 = eyes/ground, 2 = submerged.
    val frogStates = remember { mutableStateListOf(0, 0, 0) }
    var appleStage by remember { mutableIntStateOf(0) }
    var revealed by remember { mutableStateOf(false) }
    var logGone by remember { mutableStateOf(false) }
    val shore = remember { listOf(Offset(111f, 89f), Offset(218f, 116f), Offset(108f, 161f)) }
    val pond = remember { listOf(Offset(180f, 125f), Offset(263f, 166f), Offset(190f, 198f)) }
    val projectiles = remember { mutableStateListOf<PondProjectile>() }
    var nextShotId by remember { mutableLongStateOf(0L) }
    var projectileFrame by remember { mutableLongStateOf(0L) }
    var jawStarted by remember { mutableLongStateOf(0L) }
    val shotFonts = remember {
        listOf(FontFamily.SansSerif, FontFamily.Serif, FontFamily.Monospace,
            FontFamily(Font(R.font.fraunces_semibold, FontWeight.SemiBold)))
    }
    var scenePixelWidth by remember { mutableFloatStateOf(360f) }
    val textMeasurer = rememberTextMeasurer()
    val shotTextStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold)
    val density = LocalDensity.current
    val presses = remember { List(7) { MutableInteractionSource() } }
    val pressed = presses.map { it.collectIsPressedAsState().value }
    val progress = remember { Animatable(0f) }
    val bob = remember { Animatable(0f) }
    val floating = frogStates.any { it == 1 }
    LaunchedEffect(active, motion, floating) {
        bob.snapTo(0f)
        if (active && motion && floating) {
            while (true) {
                bob.animateTo(1f, tween(1200))
                bob.animateTo(-1f, tween(1200))
            }
        }
    }
    LaunchedEffect(active, motion, projectiles.isNotEmpty()) {
        if (!active) {
            projectiles.clear(); jawStarted = 0L
            return@LaunchedEffect
        }
        while (projectiles.isNotEmpty()) {
            if (motion) {
                withFrameNanos { now ->
                    projectileFrame = now
                    projectiles.removeAll { (now - it.bornNanos) / 1_000_000_000f >= it.lifetime }
                }
            } else {
                val now = System.nanoTime()
                projectiles.removeAll { (now - it.bornNanos) / 1_000_000_000f >= .65f }
                val next = projectiles.minOfOrNull { it.bornNanos + 650_000_000L } ?: break
                delay(((next - now) / 1_000_000L).coerceAtLeast(1L))
            }
        }
    }
    LaunchedEffect(serial, active, motion) {
        if (!active) {
            progress.snapTo(0f); action = null
            appleStage = 0; revealed = false; logGone = false
            frogStates.indices.forEach { frogStates[it] = 0 }
            return@LaunchedEffect
        }
        val current = action ?: return@LaunchedEffect
        progress.snapTo(0f)
        val duration = when (current) {
            "frog" -> 850
            "submerge" -> 420
            "appleRoll" -> 1000
            "apple" -> 800
            else -> 700
        }
        if (motion) progress.animateTo(1f, tween(duration, easing = LinearEasing)) else progress.snapTo(1f)
        when (current) {
            "frog" -> frogStates[frog] = 1
            "submerge" -> frogStates[frog] = 2
            "apple" -> appleStage = 1
            "appleRoll" -> appleStage = 2
            "rock" -> revealed = true
            "log" -> logGone = true
        }
        action = null
        progress.snapTo(0f)
    }
    fun play(kind: String, whichFrog: Int = 0) {
        if (active && action == null) { frog = whichFrog; action = kind; serial++ }
    }
    fun shoot() {
        if (!active) return
        val velocity = Offset(-245f - Random.nextFloat() * 70f, -85f - Random.nextFloat() * 40f)
        val spin = -160f + Random.nextFloat() * 320f
        val font = shotFonts.random()
        val textSize = textMeasurer.measure("Kvekk!", style = shotTextStyle.copy(fontFamily = font), softWrap = false).size
        val width = textSize.width.toFloat()
        val height = textSize.height.toFloat()
        val exitMargin = sqrt(width * width + height * height) * 360f / scenePixelWidth.coerceAtLeast(1f)
        val lifetime = if (motion) (285f + exitMargin) / -velocity.x + .03f else .65f
        val now = System.nanoTime()
        projectiles.add(PondProjectile(nextShotId++, now, velocity, spin, font, textSize, lifetime))
        projectileFrame = now
        jawStarted = now
    }
    val shootOnDown by rememberUpdatedState({ shoot() })
    val canShoot by rememberUpdatedState(active)
    BoxWithConstraints(modifier.fillMaxWidth().height(220.dp).clipToBounds().onGloballyPositioned {
        val bounds = it.boundsInWindow()
        scenePixelWidth = it.size.width.toFloat()
        visible = bounds.width > 0 && bounds.height > 0 && bounds.right > 0 && bounds.left < view.width && bounds.bottom > 0 && bounds.top < view.height
    }) {
        val sceneWidth = maxWidth
        Canvas(Modifier.fillMaxSize().clearAndSetSemantics {}) {
            val scaleX = size.width / 360f
            val scaleY = size.height / 220f
            fun DrawScope.pressSquash(index: Int, contact: Offset, draw: DrawScope.() -> Unit) {
                val held = pressed[index] && active && (action == null || index == 3)
                scale(if (held) 1.06f else 1f, if (held) .9f else 1f, contact, draw)
            }
            scale(scaleX, scaleY, Offset.Zero) {
                // Continuous banks, roots and edge canopies place every object in one clearing.
                val water = Path().apply {
                    moveTo(78f, 99f); cubicTo(148f, 78f, 292f, 82f, 360f, 125f)
                    lineTo(360f, 220f); lineTo(41f, 220f)
                    cubicTo(85f, 183f, 153f, 169f, 151f, 143f)
                    cubicTo(149f, 123f, 108f, 122f, 78f, 99f); close()
                }
                drawPath(water, if (dark) p.water else p.body.copy(alpha = .19f))
                val bank = Path().apply {
                    moveTo(0f, 77f); cubicTo(45f, 83f, 81f, 88f, 108f, 110f)
                    cubicTo(126f, 126f, 178f, 131f, 152f, 155f)
                    cubicTo(127f, 176f, 175f, 192f, 139f, 207f)
                    cubicTo(118f, 215f, 89f, 207f, 77f, 220f)
                    lineTo(0f, 220f); close()
                }
                drawPath(bank, p.foliage.copy(alpha = .34f))
                val farBank = Path().apply {
                    moveTo(211f, 91f); cubicTo(265f, 68f, 324f, 81f, 360f, 95f)
                    lineTo(360f, 132f); cubicTo(310f, 104f, 255f, 100f, 211f, 91f); close()
                }
                drawPath(farBank, p.foliage.copy(alpha = .3f))
                val rightBank = Path().apply {
                    moveTo(360f, 152f); cubicTo(338f, 160f, 288f, 175f, 272f, 196f)
                    cubicTo(252f, 215f, 219f, 211f, 208f, 220f)
                    lineTo(360f, 220f); close()
                }
                drawPath(rightBank, p.foliage.copy(alpha = .4f))
                val trunk = Path().apply {
                    moveTo(15f, 136f); cubicTo(34f, 103f, 27f, 61f, 24f, 31f)
                    lineTo(40f, 29f); cubicTo(37f, 48f, 40f, 64f, 55f, 69f)
                    lineTo(85f, 56f); lineTo(88f, 62f); lineTo(55f, 81f)
                    cubicTo(40f, 89f, 38f, 113f, 52f, 129f)
                    lineTo(35f, 122f); lineTo(30f, 137f); close()
                }
                drawPath(trunk, p.wood.copy(alpha = .74f))
                val crown = Path().apply {
                    moveTo(4f, 39f)
                    cubicTo(1f, 24f, 15f, 13f, 29f, 18f)
                    cubicTo(40f, 7f, 61f, 10f, 68f, 21f)
                    cubicTo(86f, 12f, 108f, 21f, 105f, 37f)
                    cubicTo(118f, 49f, 103f, 63f, 88f, 56f)
                    cubicTo(76f, 72f, 53f, 69f, 47f, 58f)
                    cubicTo(30f, 70f, 12f, 60f, 15f, 49f)
                    cubicTo(8f, 49f, 3f, 45f, 4f, 39f); close()
                }
                drawPath(crown, p.foliage)
                val rightTree = Path().apply {
                    moveTo(339f, 41f); lineTo(351f, 40f)
                    cubicTo(348f, 59f, 348f, 76f, 357f, 101f)
                    lineTo(344f, 104f); lineTo(344f, 76f); lineTo(331f, 80f)
                    cubicTo(341f, 63f, 342f, 55f, 339f, 41f); close()
                }
                drawPath(rightTree, p.wood.copy(alpha = .61f))
                val rightLeaves = Path().apply {
                    moveTo(287f, 36f)
                    cubicTo(285f, 23f, 299f, 15f, 312f, 21f)
                    cubicTo(321f, 10f, 339f, 14f, 344f, 25f)
                    cubicTo(358f, 21f, 361f, 35f, 355f, 43f)
                    cubicTo(365f, 58f, 348f, 68f, 338f, 59f)
                    cubicTo(327f, 73f, 307f, 65f, 308f, 54f)
                    cubicTo(293f, 60f, 280f, 47f, 287f, 36f); close()
                }
                drawPath(rightLeaves, p.foliage)
                // Two quiet water marks leave the central pond open.
                drawLine(p.body.copy(alpha = .35f), Offset(173f, 178f), Offset(203f, 178f), 1.4f)
                drawLine(p.body.copy(alpha = .35f), Offset(259f, 120f), Offset(281f, 120f), 1.4f)
                val pad = Path().apply {
                    moveTo(238f, 154f); lineTo(230f, 164f)
                    cubicTo(196f, 163f, 209f, 148f, 237f, 149f)
                    cubicTo(267f, 146f, 276f, 163f, 246f, 165f); close()
                }
                drawPath(pad, p.foliage.copy(alpha = .7f))
                fun ripple(center: Offset, phase: Float) {
                    val radius = 5f + phase * 15f
                    drawOval(p.body.copy(alpha = (1f - phase) * .7f), center - Offset(radius, radius * .25f),
                        Size(radius * 2f, radius * .5f), style = Stroke(1.2f))
                }
                val t = progress.value
                if (appleStage < 2) {
                    pressSquash(4, if (appleStage == 0) Offset(70f, 51f) else Offset(60f, 142f)) {
                        val falling = action == "apple"
                        val rolling = action == "appleRoll"
                        val fall = if (falling) (t / .72f).coerceAtMost(1f) else if (appleStage == 1) 1f else 0f
                        val bounce = if (falling && t > .72f) sin((t - .72f) / .28f * Math.PI).toFloat() * 7f else 0f
                        val roll = if (rolling) (t / .78f).coerceAtMost(1f) else 0f
                        val apple = if (rolling) Offset(60f + 104f * roll, 135f + 29f * roll * roll)
                            else Offset(70f - 10f * fall, 62f + 73f * fall * fall - bounce)
                        val sink = if (rolling) ((t - .78f) / .22f).coerceIn(0f, 1f) else 0f
                        if (sink < 1f) {
                            clipRect(bottom = if (rolling && sink > 0f) 171f else 220f) {
                                rotate(if (rolling) roll * 360f else 0f, apple) {
                                    val center = apple + Offset(0f, sink * 18f)
                                    drawCircle(brand, 7f, center)
                                    drawLine(p.ink, center - Offset(0f, 6f), center - Offset(-2f, 11f), 1.8f)
                                }
                            }
                        }
                        if (rolling && t > .76f) ripple(Offset(164f, 168f), ((t - .76f) / .24f).coerceIn(0f, 1f))
                    }
                }
                for (index in 0..2) {
                    val contact = if (frogStates[index] == 1) pond[index] else shore[index] + Offset(if (index == 2) 17.5f else 19.5f, if (index == 2) 35f else 39f)
                    pressSquash(index, contact) {
                        val state = frogStates[index]
                        val diving = action == "frog" && frog == index
                        val submerging = action == "submerge" && frog == index
                        val width = if (index == 2) 35f else 39f
                        val tint = when (index) { 0 -> p.body; 1 -> brand; else -> walnut }
                        val dive = if (diving) ((t - .10f) / .66f).coerceIn(0f, 1f) else 0f
                        if (state == 0 && (!diving || dive < 1f)) {
                            val from = shore[index] + Offset(width / 2f, width)
                            val entry = ((dive - .8f) / .2f).coerceIn(0f, 1f)
                            val foot = from + (pond[index] - from) * dive - Offset(0f, sin(dive * Math.PI).toFloat() * 37f) + Offset(0f, entry * width)
                            val stretch = when {
                                !diving -> 0f
                                t < .10f -> -sin(t / .10f * Math.PI).toFloat() * .12f
                                else -> sin(dive * Math.PI).toFloat() * .12f
                            }
                            clipRect(bottom = if (entry > 0f) pond[index].y else 220f) {
                                scale(1f - stretch, 1f + stretch, foot) {
                                    val origin = foot - Offset(width / 2f, width)
                                    if (index == 0 && companion != null) companion.draw(this, foot, width)
                                    else {
                                        drawFrog(origin, width, tint)
                                        // Cream eye openings plus small pupils stay legible at scene scale.
                                        for (eye in listOf(32f, 72f)) {
                                            val center = origin + Offset(eye * width / 100f, 32f * width / 100f)
                                            drawRect(p.belly, center - Offset(width * .04f, width * .04f), Size(width * .08f, width * .08f))
                                            drawRect(p.ink, center - Offset(width * .019f, width * .019f), Size(width * .048f, width * .048f))
                                        }
                                    }
                                }
                            }
                        }
                        if (state == 1 || (diving && dive >= 1f)) {
                            val surface = pond[index]
                            val sink = if (submerging) t else 0f
                            val float = if (motion && state == 1 && !submerging) bob.value * (1.1f + index * .15f) else 0f
                            clipRect(bottom = surface.y + 1f) {
                                for (eye in listOf(-6f, 6f)) {
                                    val top = surface + Offset(eye - 3.5f, -7f + float + sink * 12f)
                                    drawOval(p.belly, top, Size(7f, 8f))
                                    drawRoundRect(p.ink, top + Offset(3f, 2.5f), Size(2.5f, 3.5f), androidx.compose.ui.geometry.CornerRadius(.5f))
                                }
                            }
                            if (submerging) ripple(surface, t)
                            else if (diving) ripple(surface, ((t - .76f) / .24f).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            // Draw both clipped parts at final pixel resolution; the original diagonal is the jaw seam.
            pressSquash(3, Offset(296f * scaleX, 100f * scaleY)) {
                translate(274f * scaleX, 59f * scaleY) {
                    val logoSize = Size(44f * scaleX, 44f * scaleY)
                    val upperJaw = Path().apply {
                        moveTo(0f, 0f); lineTo(logoSize.width, 0f)
                        lineTo(logoSize.width, logoSize.height * 365f / 800f)
                        lineTo(0f, logoSize.height * 68f / 800f); close()
                    }
                    fun DrawScope.drawLogo() {
                        with(logo) { draw(logoSize, colorFilter = ColorFilter.tint(walnut)) }
                    }
                    val shot = (projectileFrame - jawStarted).coerceAtLeast(0L) / 1_000_000_000f
                    val gape = if (motion && jawStarted != 0L && projectiles.isNotEmpty()) when {
                        shot < .060f -> shot / .060f
                        shot < .100f -> 1f
                        shot < .180f -> 1f - (shot - .100f) / .080f
                        else -> 0f
                    } else 0f
                    if (gape == 0f) drawLogo() else {
                        clipPath(upperJaw, clipOp = ClipOp.Difference) { drawLogo() }
                        rotate(18f * gape, Offset(logoSize.width * 606f / 800f, logoSize.height * 293f / 800f)) {
                            clipPath(upperJaw) { drawLogo() }
                        }
                    }
                }
            }
            scale(scaleX, scaleY, Offset.Zero) {
                if (!logGone) {
                    pressSquash(5, Offset(66f, 200f)) {
                        val roll = if (action == "log") progress.value else 0f
                        val center = Offset(66f - roll * 132f, 194f)
                        // Stable ground contact: the cylinder rolls about its long axis, not end over end.
                        rotate(-8f, center) {
                            drawWoodlandLog(Offset(35f - roll * 132f, 200f), 65f, p)
                            if (action == "log") {
                                val phase = roll * Math.PI.toFloat() * 3f
                                val end = Offset(42f - roll * 132f, 192f)
                                drawLine(p.ink.copy(alpha = .45f), end,
                                    end + Offset(cos(phase) * 4f, sin(phase) * 5f), 1f)
                                val stripeY = 191f + sin(phase) * 4f
                                drawLine(p.ink.copy(alpha = .25f), Offset(57f - roll * 132f, stripeY),
                                    Offset(90f - roll * 132f, stripeY), 1f)
                            }
                        }
                    }
                }
                translate(0f, 38f) {
                    val roll = if (revealed) 1f else if (action == "rock") progress.value else 0f
                    if (revealed || action == "rock") {
                        pressSquash(6, Offset(309f, 164f)) {
                            // The gem stays in place underneath the rolling stone.
                            scale(.75f, .75f, Offset(309f, 147.5f)) {
                                val ice = Color(0xFFE5F8FF)
                                val gem = Path().apply {
                                    moveTo(299f, 131f); lineTo(319f, 131f); lineTo(327f, 141f)
                                    lineTo(309f, 164f); lineTo(291f, 141f); close()
                                }
                                drawPath(gem, Color(0xFFBCEBFA))
                                val crown = Path().apply {
                                    moveTo(299f, 131f); lineTo(319f, 131f); lineTo(316f, 141f)
                                    lineTo(302f, 141f); close()
                                }
                                drawPath(crown, ice)
                                val leftFacet = Path().apply {
                                    moveTo(291f, 141f); lineTo(302f, 141f); lineTo(309f, 164f); close()
                                }
                                drawPath(leftFacet, Color(0xFF73BCD8))
                                val rightFacet = Path().apply {
                                    moveTo(316f, 141f); lineTo(327f, 141f); lineTo(309f, 164f); close()
                                }
                                drawPath(rightFacet, Color(0xFF397F9E))
                                drawLine(ice, Offset(291f, 141f), Offset(327f, 141f), 1.2f)
                                drawLine(ice.copy(alpha = .8f), Offset(302f, 141f), Offset(309f, 164f), 1f)
                                drawLine(ice.copy(alpha = .8f), Offset(316f, 141f), Offset(309f, 164f), 1f)
                            }
                        }
                    }
                    fun DrawScope.rollingRock() {
                        // Roll about the right ground contact; settle just inside the right edge.
                        translate(-9f * roll, 0f) {
                            rotate(90f * roll, Offset(332f, 164f)) {
                                val rock = Path().apply { moveTo(286f, 164f); lineTo(290f, 143f); quadraticTo(301f, 128f, 316f, 136f); lineTo(332f, 161f); quadraticTo(314f, 168f, 286f, 164f); close() }
                                drawPath(rock, rockColor)
                            }
                        }
                    }
                    if (revealed) rollingRock() else pressSquash(6, Offset(309f, 164f)) { rollingRock() }
                }
                // Foreground reeds overlap the shore and anchor the rock/log in the landscape.
                fun reeds(x: Float, y: Float, height: Float) {
                    val leaves = Path().apply {
                        moveTo(x, y); quadraticTo(x - 17f, y - height, x - 20f, y - height)
                        quadraticTo(x - 3f, y - height * .63f, x + 2f, y)
                        quadraticTo(x + 4f, y - height * .95f, x + 11f, y - height)
                        quadraticTo(x + 8f, y - height * .4f, x + 7f, y)
                        quadraticTo(x + 20f, y - height * .7f, x + 26f, y - height * .65f)
                        quadraticTo(x + 14f, y - height * .18f, x + 11f, y); close()
                    }
                    drawPath(leaves, p.foliage)
                }
                reeds(15f, 215f, 37f)
                reeds(343f, 211f, 40f)
                reeds(312f, 104f, 20f)
                drawLine(p.ink.copy(alpha = .35f), Offset(43f, 147f), Offset(77f, 151f), 1.5f)

            }
        }
        if (dark) PondFireflies(active = active, motion = motion, modifier = Modifier.fillMaxSize())
        // Artwork uses a 360×220 coordinate space; targets remain 48dp at every width.
        fun Modifier.target(index: Int, x: Float, y: Float, label: String, onClick: () -> Unit): Modifier =
            offset(x = (sceneWidth * (x / 360f) - 24.dp).coerceIn(0.dp, (sceneWidth - 48.dp).coerceAtLeast(0.dp)), y = (y - 24f).dp).size(48.dp)
                .semantics { contentDescription = label }.clickable(interactionSource = presses[index], indication = null, enabled = active && action == null, role = Role.Button, onClick = onClick)
        for (index in 0..2) {
            if (frogStates[index] < 2) {
                val center = if (frogStates[index] == 1) pond[index] else shore[index] + Offset(if (index == 2) 18f else 20f, 23f)
                val name = when (index) { 0 -> if (companion != null) "your frog" else "the sage frog"; 1 -> "the orange frog"; else -> "the brown frog" }
                Box(Modifier.target(index, center.x, center.y, if (frogStates[index] == 1) "Submerge $name" else "Make $name jump into the pond") {
                    play(if (frogStates[index] == 1) "submerge" else "frog", index)
                })
            }
        }
        // Dedicated down gesture: no release click, while accessibility invokes the same action.
        Box(Modifier.offset(x = (sceneWidth * (296f / 360f) - 24.dp).coerceIn(0.dp, (sceneWidth - 48.dp).coerceAtLeast(0.dp)), y = 58.dp)
            .size(48.dp).semantics {
                contentDescription = "Make the K logo frog shoot Kvekk"
                role = Role.Button
                if (!canShoot) disabled()
                onClick { if (canShoot) { shootOnDown(); true } else false }
            }.pointerInput(active) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (canShoot) {
                        down.consume()
                        val press = PressInteraction.Press(down.position)
                        presses[3].tryEmit(press)
                        try {
                            shootOnDown()
                            val up = waitForUpOrCancellation()
                            presses[3].tryEmit(if (up == null) PressInteraction.Cancel(press) else PressInteraction.Release(press))
                            up?.consume()
                        } finally {
                            presses[3].tryEmit(PressInteraction.Cancel(press))
                        }
                    }
                }
            })
        if (appleStage < 2) Box(Modifier.target(4, if (appleStage == 1) 60f else 70f, if (appleStage == 1) 135f else 62f,
            if (appleStage == 1) "Roll the apple into the pond" else "Drop the apple") { play(if (appleStage == 1) "appleRoll" else "apple") })
        if (!logGone) Box(Modifier.target(5, 66f, 190f, "Roll the log") { play("log") })
        Box(Modifier.target(6, 309f, 186f, if (revealed) "Open nixo.no in your browser" else "Roll the rock to reveal the diamond") {
            if (revealed) runCatching { uri.openUri("https://nixo.no") }.onFailure {
                Toast.makeText(context, "Couldn’t open the website. Try again.", Toast.LENGTH_SHORT).show()
            } else play("rock")
        })
        for (shot in projectiles) key(shot.id) {
            val flight = if (motion) (projectileFrame - shot.bornNanos).coerceAtLeast(0L) / 1_000_000_000f else 0f
            val mouth = Offset(283f, 64f)
            val position = if (motion) mouth + shot.velocity * flight + Offset(0f, 240f * flight * flight) else mouth
            val growth = if (motion) (.08f + flight / .07f).coerceAtMost(1f) else 1f
            Text("Kvekk!", Modifier.offset(x = sceneWidth * (position.x / 360f), y = position.y.dp)
                .size(with(density) { shot.textSize.width.toDp() }, with(density) { shot.textSize.height.toDp() }).graphicsLayer {
                    translationX = -size.width + (1f - growth) * size.width / 2f
                    translationY = -size.height / 2f
                    transformOrigin = TransformOrigin(.5f, .5f)
                    rotationZ = if (motion) shot.spin * flight else 0f
                    scaleX = growth; scaleY = growth
                    alpha = 1f
                }, textAlign = TextAlign.End,
                color = brand, style = shotTextStyle.copy(fontFamily = shot.font), softWrap = false)
        }
    }
}


/** The clock is read only by this Canvas: its ticks never recompose or redraw the pond. */
@Composable private fun PondFireflies(active: Boolean, motion: Boolean, modifier: Modifier) {
    val phase = remember { mutableFloatStateOf(0f) }
    val perches = remember {
        listOf(Offset(52f, 84f), Offset(103f, 55f), Offset(156f, 105f),
            Offset(211f, 57f), Offset(261f, 106f), Offset(316f, 147f))
    }
    LaunchedEffect(active, motion) {
        if (active && motion) {
            var previous = 0L
            while (true) {
                withFrameNanos { now ->
                    if (previous != 0L) {
                        phase.floatValue = (phase.floatValue + (now - previous) / 1_000_000_000f) % 24f
                    }
                    previous = now
                }
                // Slow drift needs no display-rate clock; cap redraws around 30fps.
                delay(32L)
            }
        }
    }
    Canvas(modifier.graphicsLayer().clearAndSetSemantics {}) {
        val time = if (motion) phase.floatValue * (Math.PI.toFloat() * 2f / 24f) else 0f
        scale(size.width / 360f, size.height / 220f, Offset.Zero) {
            perches.forEachIndexed { index, perch ->
                val seed = index * 1.73f
                val drift = if (motion) Offset(
                    sin(time * 2f + seed) * 8f + sin(time + seed) * 4f,
                    sin(time * 3f + seed) * 6f,
                ) else Offset.Zero
                val center = perch + drift
                val brightness = if (motion) .76f + .20f * sin(time * 4f + seed) else .86f
                // Bounded concentric fills give the website's warm glow without blur or particles.
                drawCircle(Color(0xFFF0D99A).copy(alpha = brightness * .07f), 6f, center)
                drawCircle(Color(0xFFF0D99A).copy(alpha = brightness * .20f), 3.25f, center)
                drawCircle(Color(0xFFF8EAC0).copy(alpha = brightness), 1.25f, center)
            }
        }
    }
}


private data class PondProjectile(
    val id: Long,
    val bornNanos: Long,
    val velocity: Offset,
    val spin: Float,
    val font: FontFamily,
    val textSize: IntSize,
    val lifetime: Float,
)
