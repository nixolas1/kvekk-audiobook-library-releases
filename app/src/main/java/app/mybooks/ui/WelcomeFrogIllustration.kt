package app.mybooks.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.clearAndSetSemantics

internal enum class WelcomeIllustrationKind { FOLDER, READY, LAB }

/** Small self-contained story scenes, with no baked-in text or interactive decoration. */
@Composable internal fun WelcomeFrogIllustration(kind: WelcomeIllustrationKind, modifier: Modifier = Modifier) {
    val palette = storyFrogPalette()
    val brand = MaterialTheme.colorScheme.primary
    val view = LocalView.current
    val motion = rememberFrogMotionAllowed()
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value == Lifecycle.State.RESUMED
    var visible by remember { mutableStateOf(false) }
    var phase by remember { mutableFloatStateOf(0f) }
    val animate = kind != WelcomeIllustrationKind.FOLDER && motion && resumed && visible
    LaunchedEffect(animate, kind) {
        phase = 0f
        if (animate) {
            var start = 0L
            while (true) withFrameNanos { now ->
                if (start == 0L) start = now
                phase = ((now - start) % 8_000_000_000L) / 8_000_000_000f
            }
        }
    }
    Canvas(modifier.clearAndSetSemantics {}.onGloballyPositioned {
        val bounds = it.boundsInWindow()
        visible = bounds.width > 0 && bounds.height > 0 && bounds.right > 0 && bounds.left < view.width && bounds.bottom > 0 && bounds.top < view.height
    }) {
        val artWidth = if (kind == WelcomeIllustrationKind.LAB) 160f else 360f
        val artHeight = when (kind) {
            WelcomeIllustrationKind.LAB -> 160f
            WelcomeIllustrationKind.READY -> 200f
            WelcomeIllustrationKind.FOLDER -> 180f
        }
        val factor = minOf(size.width / artWidth, size.height / artHeight)
        translate((size.width - artWidth * factor) / 2, (size.height - artHeight * factor) / 2) {
            scale(factor, factor, Offset.Zero) {
                when (kind) {
                    WelcomeIllustrationKind.FOLDER -> drawFolderStory(palette)
                    WelcomeIllustrationKind.READY -> drawReadyStory(palette, brand, phase)
                    WelcomeIllustrationKind.LAB -> drawLabStory(palette, phase)
                }
            }
        }
    }
}

private fun DrawScope.drawFolderStory(p: StoryFrogPalette) {
    drawWoodlandTree(Offset(39f, 146f), 100f, p, .36f)
    drawWoodlandTree(Offset(300f, 146f), 73f, p, .26f)
    drawOval(p.body.copy(alpha = .16f), Offset(30f, 141f), Size(300f, 24f))
    // The folder's back and its books are behind the frog's extended book-holding hand.
    val folder = Path().apply {
        moveTo(184f, 105f); lineTo(184f, 72f); quadraticTo(184f, 66f, 192f, 66f)
        lineTo(217f, 66f); lineTo(226f, 75f); lineTo(288f, 75f)
        quadraticTo(294f, 75f, 294f, 82f); lineTo(294f, 145f); lineTo(187f, 145f); close()
    }
    drawPath(folder, p.accent)
    drawStoryBook(Offset(212f, 82f), Size(18f, 55f), p.cheek, p)
    drawStoryBook(Offset(235f, 74f), Size(21f, 64f), p.body, p)
    drawStoryBook(Offset(261f, 86f), Size(16f, 51f), p.ink.copy(alpha = .76f), p)
    val front = Path().apply {
        moveTo(176f, 100f); lineTo(302f, 100f); lineTo(289f, 151f)
        quadraticTo(287f, 155f, 280f, 155f); lineTo(192f, 155f); close()
    }
    drawPath(front, p.accent)
    drawLine(p.belly.copy(alpha = .65f), Offset(186f, 107f), Offset(290f, 107f), 2f, StrokeCap.Round)
    drawStoryFrog(Offset(83f, 49f), 112f, p, StoryFrogPose.Reading)
    // A book is actually being shelved, rather than floating beside a decorative mascot.
    drawStoryBook(Offset(176f, 106f), Size(17f, 31f), p.cheek, p)
    drawCircle(p.body, 4f, Offset(183f, 126f))
    drawWoodlandFlower(Offset(54f, 157f), 20f, p)
    drawWoodlandFlower(Offset(315f, 154f), 26f, p.copy(cheek = p.accent))
    drawWoodlandLeaf(Offset(75f, 153f), 12f, p.body, -20f)
}

private fun DrawScope.drawReadyStory(p: StoryFrogPalette, brand: Color, phase: Float) {
    // The clearing and open water carry the composition; frogs are small discoveries within it.
    drawWoodlandTree(Offset(89f, 124f), 92f, p, .17f)
    drawWoodlandTree(Offset(153f, 115f), 84f, p, .12f)
    drawWoodlandTree(Offset(220f, 119f), 95f, p, .15f)
    drawWoodlandTree(Offset(279f, 137f), 111f, p, .21f)
    drawOval(p.body.copy(alpha = .21f), Offset(25f, 91f), Size(313f, 99f))
    val water = p.water
    drawOval(water, Offset(69f, 104f), Size(247f, 77f))
    // Low, widely spaced water marks leave generous quiet water between the banks.
    drawArc(p.belly.copy(alpha = .5f), 16f, 105f, false, Offset(124f, 118f), Size(83f, 16f), style = Stroke(1.1f))
    drawArc(p.belly.copy(alpha = .4f), 14f, 92f, false, Offset(136f, 152f), Size(63f, 13f), style = Stroke(1f))
    drawArc(p.belly.copy(alpha = .38f), 192f, 88f, false, Offset(254f, 135f), Size(35f, 11f), style = Stroke(.9f))
    drawWoodlandLog(Offset(65f, 149f), 60f, p)
    drawFrog(Offset(78f, 108f), 27f, p.accent)
    // The original squat square-eye mark remains legible at these intentionally small scales.
    val float = kotlin.math.sin(phase * Math.PI * 2).toFloat()
    translate(0f, float * 1.2f) {
        rotate(float * 1.2f, Offset(230f, 155f)) {
            drawArc(p.body, 30f, 310f, true, Offset(208f, 151f), Size(43f, 12f))
            drawFrog(Offset(213f, 123f), 30f, p.ink.copy(alpha = .87f))
        }
    }
    translate(0f, -float * .8f) {
        drawArc(p.body, 195f, 310f, true, Offset(164f, 113f), Size(31f, 9f))
        drawFrog(Offset(169f, 92f), 22f, brand)
    }
    // Taller foreground trees frame the pond rather than filling its centre.
    drawWoodlandTree(Offset(31f, 175f), 151f, p, .66f)
    drawWoodlandTree(Offset(330f, 173f), 144f, p, .57f)
    drawWoodlandLeaf(Offset(56f, 180f), 15f, p.body, -18f)
    drawWoodlandFlower(Offset(47f, 185f), 18f, p)
    drawWoodlandFlower(Offset(300f, 184f), 16f, p.copy(cheek = p.accent))
    listOf(Offset(285f, 174f), Offset(292f, 177f), Offset(300f, 171f)).forEachIndexed { i, base ->
        drawLine(p.body, base, base - Offset(2f - i, 18f + i * 3f), 1.5f, StrokeCap.Round)
    }
}

/** A square composition keeps both the curious face and flask readable at 88dp. */
private fun DrawScope.drawLabStory(p: StoryFrogPalette, phase: Float) {
    drawOval(p.body.copy(alpha = .13f), Offset(5f, 145f), Size(148f, 12f))
    drawStoryFrog(Offset(1f, 49f), 102f, p, StoryFrogPose.Curious)
    val cap = Path().apply {
        moveTo(41f, 75f); quadraticTo(42f, 47f, 57f, 29f)
        quadraticTo(56f, 46f, 70f, 53f); lineTo(77f, 77f); close()
    }
    drawPath(cap, p.accent)
    drawOval(p.accent, Offset(38f, 72f), Size(43f, 8f))
    drawCircle(p.belly, 2.8f, Offset(55f, 60f))
    val flask = Path().apply {
        moveTo(117f, 98f); lineTo(129f, 98f); lineTo(129f, 116f)
        lineTo(145f, 139f); quadraticTo(151f, 150f, 139f, 151f)
        lineTo(109f, 151f); quadraticTo(98f, 150f, 103f, 140f)
        lineTo(117f, 116f); close()
    }
    drawPath(flask, p.belly)
    drawPath(flask, p.ink.copy(alpha = .7f), style = Stroke(2f))
    val liquid = Path().apply {
        moveTo(111f, 131f); quadraticTo(121f, 126f, 136f, 131f)
        lineTo(143f, 142f); quadraticTo(145f, 147f, 138f, 147f)
        lineTo(110f, 147f); quadraticTo(104f, 147f, 108f, 140f); close()
    }
    drawPath(liquid, p.body)
    listOf(Offset(122f, 87f), Offset(136f, 72f), Offset(126f, 56f)).forEachIndexed { i, point ->
        val rise = if (phase == 0f) 0f else (phase + i * .31f) % 1f
        drawCircle(p.body.copy(alpha = .7f - rise * .3f), 3f + i * .5f, point - Offset(0f, rise * 9f), style = Stroke(1.5f))
    }
    drawLine(p.ink, Offset(113f, 98f), Offset(133f, 98f), 2f, StrokeCap.Round)
}

internal fun DrawScope.drawStoryBook(origin: Offset, dimensions: Size, color: Color, p: StoryFrogPalette) {
    drawRoundRect(color, origin, dimensions, androidx.compose.ui.geometry.CornerRadius(2f))
    drawLine(p.belly, origin + Offset(dimensions.width * .25f, 4f), origin + Offset(dimensions.width * .25f, dimensions.height - 4f), 1.5f)
    if (dimensions.height > 20f) drawLine(p.belly.copy(alpha = .7f), origin + Offset(4f, 8f), origin + Offset(dimensions.width - 3f, 8f), 1f)
}

internal fun DrawScope.drawWoodlandTree(base: Offset, height: Float, p: StoryFrogPalette, opacity: Float = 1f) {
    val trunk = p.wood.copy(alpha = opacity * .65f)
    drawLine(trunk, base, base - Offset(2f, height * .72f), height * .045f, StrokeCap.Round)
    drawLine(trunk, base - Offset(1f, height * .44f), base - Offset(height * .16f, height * .62f), height * .026f)
    val foliage = p.foliage.copy(alpha = opacity)
    drawOval(foliage, base - Offset(height * .24f, height), Size(height * .43f, height * .57f))
    drawOval(foliage, base - Offset(height * .36f, height * .77f), Size(height * .45f, height * .36f))
    drawOval(foliage, base - Offset(height * .02f, height * .82f), Size(height * .3f, height * .39f))
}

internal fun DrawScope.drawWoodlandFlower(base: Offset, height: Float, p: StoryFrogPalette) {
    val top = base - Offset(1f, height)
    drawLine(p.body, base, top, 1.4f, StrokeCap.Round)
    drawWoodlandLeaf(base - Offset(0f, height * .3f), height * .32f, p.body, -30f)
    for (i in 0..4) {
        val a = i * Math.PI * 2 / 5
        drawOval(p.cheek, top + Offset(kotlin.math.cos(a).toFloat() * 3f - 3f, kotlin.math.sin(a).toFloat() * 3f - 3f), Size(6f, 6f))
    }
    drawCircle(p.accent, 2.3f, top)
}

internal fun DrawScope.drawWoodlandLeaf(origin: Offset, width: Float, color: Color, tilt: Float = 0f) {
    val leaf = Path().apply {
        moveTo(origin.x, origin.y)
        cubicTo(origin.x - width * .3f, origin.y - width * .7f, origin.x + width * .6f, origin.y - width, origin.x + width, origin.y - width * .5f)
        cubicTo(origin.x + width * .7f, origin.y, origin.x + width * .2f, origin.y + width * .1f, origin.x, origin.y); close()
    }
    rotate(tilt, origin) { drawPath(leaf, color) }
}

internal fun DrawScope.drawWoodlandLog(origin: Offset, width: Float, p: StoryFrogPalette) {
    drawRoundRect(p.accent, origin - Offset(0f, width * .24f), Size(width, width * .25f), androidx.compose.ui.geometry.CornerRadius(5f))
    drawOval(p.belly, origin - Offset(2f, width * .24f), Size(width * .22f, width * .25f))
    drawOval(p.ink.copy(alpha = .4f), origin - Offset(-2f, width * .19f), Size(width * .11f, width * .15f), style = Stroke(1f))
    drawLine(p.ink.copy(alpha = .3f), origin + Offset(width * .3f, -width * .16f), origin + Offset(width * .87f, -width * .16f), 1.2f)
}
