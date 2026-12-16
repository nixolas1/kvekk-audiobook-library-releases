package app.mybooks.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform

internal data class FrogPaint(val skin: Color, val shadow: Color, val belly: Color)

internal fun frogPaint(color: FrogChoice): FrogPaint = when (color) {
    FrogChoice.LEAF -> FrogPaint(Color(0xFF9CDB65), Color(0xFF5BA657), Color(0xFFF3F5B3))
    FrogChoice.MINT -> FrogPaint(Color(0xFF61D1AB), Color(0xFF29977F), Color(0xFFDCF6BA))
    FrogChoice.SKY -> FrogPaint(Color(0xFF78D1ED), Color(0xFF4399BB), Color(0xFFDBF7E8))
    FrogChoice.PEACH -> FrogPaint(Color(0xFFFAAC80), Color(0xFFDD765C), Color(0xFFFFF0C2))
    FrogChoice.LILAC -> FrogPaint(Color(0xFFC4A5EB), Color(0xFF916ABA), Color(0xFFFFF0DA))
    FrogChoice.HONEY -> FrogPaint(Color(0xFFF2CE58), Color(0xFFD89233), Color(0xFFFFF4BD))
    FrogChoice.CORAL -> FrogPaint(Color(0xFFFF8877), Color(0xFFD65856), Color(0xFFFFE2BE))
    FrogChoice.COCOA -> FrogPaint(Color(0xFFC58F69), Color(0xFF8A594A), Color(0xFFFFDFAD))
    FrogChoice.LAGOON -> FrogPaint(Color(0xFF2DB8B1), Color(0xFF087E89), Color(0xFFC6F7DE))
    FrogChoice.ROSE -> FrogPaint(Color(0xFFF79CC3), Color(0xFFCB5C8D), Color(0xFFFFE2D9))
    FrogChoice.BLUEBERRY -> FrogPaint(Color(0xFF879BEA), Color(0xFF5264B1), Color(0xFFE8E5FF))
    FrogChoice.MOONLIGHT -> FrogPaint(Color(0xFFE3E9EE), Color(0xFF9CABC4), Color(0xFFFFF9DD))
    else -> error("Expected a frog color")
}

@Composable
internal fun FrogPortraitView(look: FrogAvatar, modifier: Modifier = Modifier, onLily: Boolean = false) {
    val art = remember(look, onLily) { FrogPortrait(look, onLily) }
    Canvas(modifier) {
        val width = minOf(size.width / (if (onLily) 1.1f else 1f), size.height / (if (onLily) .9f else .82f))
        art.draw(this, Offset(center.x, center.y + width * (if (onLily) .33f else .37f)), width)
    }
}

/** The same layered portrait at every size. Build paths once per look, never per game frame.
 * On the 100-unit canvas the feet rest at (50, 78) and the mouth is at (50, 50). */
internal class FrogPortrait(private val look: FrogAvatar, onLily: Boolean = false) {
    private class Layer(val path: Path, val fill: Color?, val edge: Color?, val stroke: Stroke?)
    private val layers = mutableListOf<Layer>()
    private val ink = Color(0xFF173E3D)
    private val paint = frogPaint(look[FrogPart.COLOR])
    private val skin = paint.skin
    private val shadow = paint.shadow
    private val belly = paint.belly

    init {
        if (onLily) lily()
        body()
        type()
        cheeks()
        mood()
        hat()
        glasses()
        neckwear()
    }

    fun draw(scope: DrawScope, feet: Offset, width: Float) {
        scope.withTransform({
            translate(feet.x - width / 2, feet.y - width * .78f)
            scale(width / 100f, width / 100f, Offset.Zero)
        }) {
            for (layer in layers) {
                layer.fill?.let { drawPath(layer.path, it) }
                if (layer.edge != null && layer.stroke != null) drawPath(layer.path, layer.edge, style = layer.stroke)
            }
        }
    }

    private fun path(fill: Color?, edge: Color? = ink, weight: Float = 2.2f, build: Path.() -> Unit) {
        val stroke = edge?.let { Stroke(weight, cap = StrokeCap.Round, join = StrokeJoin.Round) }
        layers.add(Layer(Path().apply(build), fill, edge, stroke))
    }

    private fun oval(x: Float, y: Float, rx: Float, ry: Float, fill: Color?, edge: Color? = null, weight: Float = 2f) =
        path(fill, edge, weight) { addOval(Rect(x - rx, y - ry, x + rx, y + ry)) }

    private fun box(x: Float, y: Float, w: Float, h: Float, r: Float, fill: Color?, edge: Color? = ink, weight: Float = 2f) =
        path(fill, edge, weight) { addRoundRect(RoundRect(Rect(x, y, x + w, y + h), CornerRadius(r))) }

    private fun lily() {
        path(null, Color(0xFF69B8AE), 2.3f) {
            moveTo(1f, 77f); quadraticTo(-9f, 82f, 7f, 85f); moveTo(92f, 86f); quadraticTo(108f, 82f, 101f, 77f)
        }
        path(Color(0xFF7FBC77), Color(0xFF326A57), 1.7f) {
            moveTo(78f, 83f); lineTo(61f, 79f); lineTo(84f, 82f); cubicTo(103f, 78f, 87f, 69f, 51f, 69f)
            cubicTo(4f, 68f, -9f, 82f, 29f, 86f); quadraticTo(58f, 90f, 78f, 83f); close()
        }
        path(null, Color(0xFFB0E199), 1.6f) {
            moveTo(17f, 81f); quadraticTo(28f, 84f, 39f, 83f); moveTo(75f, 74f); lineTo(84f, 76f)
        }
        oval(50f, 76f, 35f, 5f, Color(0xFF438951))
    }

    private fun body() {
        path(shadow) {
            moveTo(27f, 73f); cubicTo(6f, 84f, -1f, 58f, 16f, 54f); quadraticTo(25f, 52f, 34f, 66f); moveTo(73f, 73f)
            cubicTo(94f, 84f, 101f, 58f, 84f, 54f); quadraticTo(75f, 52f, 66f, 66f)
        }
        path(skin) {
            moveTo(15f, 41f); cubicTo(11f, 12f, 39f, 11f, 45f, 27f); quadraticTo(50f, 26f, 55f, 27f)
            cubicTo(61f, 11f, 89f, 12f, 85f, 41f); cubicTo(97f, 52f, 84f, 61f, 78f, 63f)
            quadraticTo(75f, 77f, 50f, 77f); quadraticTo(25f, 77f, 22f, 63f); cubicTo(16f, 61f, 3f, 52f, 15f, 41f)
            close()
        }
        path(shadow, null) {
            moveTo(21f, 57f); quadraticTo(50f, 68f, 79f, 57f); quadraticTo(76f, 76f, 50f, 76f)
            quadraticTo(24f, 76f, 21f, 57f); close()
        }
        path(belly, null) {
            moveTo(28f, 68f); quadraticTo(29f, 55f, 50f, 55f); quadraticTo(71f, 55f, 72f, 68f)
            quadraticTo(68f, 76f, 50f, 76f); quadraticTo(32f, 76f, 28f, 68f); close()
        }
        path(null, belly, 2.1f) {
            moveTo(19f, 28f); quadraticTo(22f, 21f, 29f, 21f); moveTo(63f, 23f); quadraticTo(67f, 20f, 72f, 21f)
        }
        path(skin) {
            moveTo(26f, 60f); quadraticTo(26f, 66f, 21f, 70f); cubicTo(14f, 68f, 14f, 76f, 21f, 75f)
            quadraticTo(25f, 81f, 30f, 76f); quadraticTo(39f, 80f, 36f, 72f); lineTo(38f, 66f)
        }
        path(skin) {
            moveTo(74f, 60f); quadraticTo(74f, 66f, 79f, 70f); cubicTo(86f, 68f, 86f, 76f, 79f, 75f)
            quadraticTo(75f, 81f, 70f, 76f); quadraticTo(61f, 80f, 64f, 72f); lineTo(62f, 66f)
        }
    }

    private fun type() {
        when (look[FrogPart.TYPE]) {
            FrogChoice.SPECKLED -> {
                oval(47f, 34f, 3.7f, 3.7f, shadow)
                oval(55f, 37f, 2f, 2f, shadow)
                oval(52f, 31f, 1.4f, 1.4f, belly)
                oval(17f, 47f, 3f, 3f, shadow)
                oval(83f, 47f, 3f, 3f, shadow)
                oval(14f, 62f, 3.4f, 3.4f, belly)
                oval(20f, 65f, 1.7f, 1.7f, belly)
                oval(86f, 62f, 3.4f, 3.4f, belly)
                oval(80f, 65f, 1.7f, 1.7f, belly)
                oval(31f, 66f, 2.8f, 2.8f, shadow)
                oval(69f, 66f, 2.8f, 2.8f, shadow)
            }
            FrogChoice.TREE -> {
                path(Color(0xFF26827C), null) {
                    moveTo(12f, 47f); quadraticTo(14f, 23f, 29f, 23f); cubicTo(47f, 23f, 49f, 42f, 34f, 46f)
                    quadraticTo(15f, 46f, 14f, 53f); close(); moveTo(88f, 47f); quadraticTo(86f, 23f, 71f, 23f)
                    cubicTo(53f, 23f, 51f, 42f, 66f, 46f); quadraticTo(85f, 46f, 86f, 53f); close()
                }
                path(null, belly, 2.8f) {
                    moveTo(14f, 51f); quadraticTo(16f, 46f, 27f, 46f); moveTo(86f, 51f)
                    quadraticTo(84f, 46f, 73f, 46f)
                }
                path(null, belly, 3.2f) { moveTo(11f, 64f); lineTo(18f, 60f); moveTo(89f, 64f); lineTo(82f, 60f) }
            }
            FrogChoice.TIGER -> {
                path(ink, null) {
                    moveTo(43f, 28f); quadraticTo(50f, 43f, 47f, 27f); quadraticTo(50f, 26f, 53f, 27f)
                    quadraticTo(50f, 43f, 57f, 28f); lineTo(54f, 39f); quadraticTo(50f, 44f, 46f, 39f); close()
                    moveTo(15f, 41f); lineTo(23f, 46f); lineTo(13f, 45f); close(); moveTo(12f, 50f); lineTo(25f, 55f)
                    lineTo(14f, 55f); close(); moveTo(85f, 41f); lineTo(77f, 46f); lineTo(87f, 45f); close()
                    moveTo(88f, 50f); lineTo(75f, 55f); lineTo(86f, 55f); close(); moveTo(10f, 60f); lineTo(22f, 63f)
                    lineTo(8f, 65f); close(); moveTo(90f, 60f); lineTo(78f, 63f); lineTo(92f, 65f); close()
                }
            }
            FrogChoice.HORNED -> {
                path(shadow) {
                    moveTo(15f, 38f); quadraticTo(12f, 30f, 12f, 12f); quadraticTo(13f, 8f, 18f, 14f)
                    lineTo(32f, 22f); quadraticTo(21f, 23f, 15f, 38f)
                }
                path(shadow) {
                    moveTo(85f, 38f); quadraticTo(88f, 30f, 88f, 12f); quadraticTo(87f, 8f, 82f, 14f)
                    lineTo(68f, 22f); quadraticTo(79f, 23f, 85f, 38f)
                }
                path(null, belly, 2f) { moveTo(16f, 17f); lineTo(22f, 21f); moveTo(84f, 17f); lineTo(78f, 21f) }
                path(shadow, null) {
                    moveTo(41f, 30f); lineTo(50f, 39f); lineTo(59f, 30f); quadraticTo(50f, 34f, 41f, 30f); close()
                }
                oval(14f, 63f, 2.9f, 2.9f, belly)
                oval(86f, 63f, 2.9f, 2.9f, belly)
            }
            FrogChoice.STARRY -> {
                path(Color(0xFFFFCF59), ink, 1.4f) {
                    moveTo(50f, 28f); lineTo(52.1f, 32.2f); lineTo(56.7f, 32.8f); lineTo(53.3f, 36.1f)
                    lineTo(54.1f, 40.7f); lineTo(50f, 38.5f); lineTo(45.9f, 40.7f); lineTo(46.7f, 36.1f)
                    lineTo(43.3f, 32.8f); lineTo(47.9f, 32.2f); close()
                }
                path(Color(0xFFFFFDF0), null) {
                    moveTo(16f, 43.5f); lineTo(17.3f, 46.2f); lineTo(20.3f, 46.6f); lineTo(18.1f, 48.7f)
                    lineTo(18.6f, 51.6f); lineTo(16f, 50.3f); lineTo(13.4f, 51.6f); lineTo(13.9f, 48.7f)
                    lineTo(11.7f, 46.6f); lineTo(14.7f, 46.2f); close()
                }
                path(Color(0xFFFFFDF0), null) {
                    moveTo(84f, 43.5f); lineTo(85.3f, 46.2f); lineTo(88.3f, 46.6f); lineTo(86.1f, 48.7f)
                    lineTo(86.6f, 51.6f); lineTo(84f, 50.3f); lineTo(81.4f, 51.6f); lineTo(81.9f, 48.7f)
                    lineTo(79.7f, 46.6f); lineTo(82.7f, 46.2f); close()
                }
                path(Color(0xFFFFCF59), null) {
                    moveTo(15f, 57.7f); lineTo(16.9f, 61.5f); lineTo(21f, 62.1f); lineTo(18f, 65f)
                    lineTo(18.7f, 69.1f); lineTo(15f, 67.2f); lineTo(11.3f, 69.1f); lineTo(12f, 65f)
                    lineTo(9f, 62.1f); lineTo(13.1f, 61.5f); close()
                }
                path(Color(0xFFFFCF59), null) {
                    moveTo(85f, 57.7f); lineTo(86.9f, 61.5f); lineTo(91f, 62.1f); lineTo(88f, 65f)
                    lineTo(88.7f, 69.1f); lineTo(85f, 67.2f); lineTo(81.3f, 69.1f); lineTo(82f, 65f)
                    lineTo(79f, 62.1f); lineTo(83.1f, 61.5f); close()
                }
                oval(30f, 65f, 2f, 2f, belly)
                oval(70f, 65f, 2f, 2f, belly)
            }
            else -> Unit
        }
    }

    private fun cheeks() {
        path(null, Color(0xFFF68177), 5.3f) { moveTo(24f, 51f); lineTo(30f, 51f); moveTo(70f, 51f); lineTo(76f, 51f) }
        path(null, Color(0xFFFFC2AA), 1.15f) {
            moveTo(24f, 51f); lineTo(25f, 50f); moveTo(28f, 51f); lineTo(29f, 50f); moveTo(70f, 51f); lineTo(71f, 50f)
            moveTo(74f, 51f); lineTo(75f, 50f)
        }
    }

    private fun mood() {
        when (look[FrogPart.MOOD]) {
            FrogChoice.HAPPY -> {
                oval(29f, 36f, 10.75f, 10.75f, Color(0xFFFFFDF0), ink)
                oval(29f, 36.5f, 6.4f, 7.6f, ink)
                oval(27.2f, 33.5f, 2.15f, 2.15f, Color.White)
                oval(71f, 36f, 10.75f, 10.75f, Color(0xFFFFFDF0), ink)
                oval(71f, 36.5f, 6.4f, 7.6f, ink)
                oval(69.2f, 33.5f, 2.15f, 2.15f, Color.White)
                path(null, ink, 2.9f) { moveTo(41f, 49f); quadraticTo(50f, 57f, 59f, 49f) }
            }
            FrogChoice.GRIN -> {
                path(null, ink, 4f) { moveTo(21f, 37f); quadraticTo(29f, 25f, 37f, 37f) }
                path(null, ink, 4f) { moveTo(63f, 37f); quadraticTo(71f, 25f, 79f, 37f) }
                path(Color(0xFF402F3C), ink, 2f) {
                    moveTo(41f, 48f); quadraticTo(50f, 51f, 59f, 48f); cubicTo(57f, 60f, 43f, 60f, 41f, 48f); close()
                }
                path(Color(0xFFF67968), null) {
                    moveTo(45f, 54f); quadraticTo(50f, 51f, 55f, 54f); quadraticTo(50f, 59f, 45f, 54f); close()
                }
            }
            FrogChoice.SLEEPY -> {
                path(null, ink, 4f) { moveTo(21f, 37f); quadraticTo(29f, 46f, 37f, 37f) }
                path(null, ink, 4f) { moveTo(63f, 37f); quadraticTo(71f, 46f, 79f, 37f) }
                path(null, ink, 2.8f) { moveTo(45f, 50f); quadraticTo(50f, 54f, 55f, 50f) }
            }
            FrogChoice.WINK -> {
                path(null, ink, 4f) { moveTo(21f, 37f); quadraticTo(29f, 25f, 37f, 37f) }
                oval(71f, 36f, 10.75f, 10.75f, Color(0xFFFFFDF0), ink)
                oval(70f, 36.5f, 6.4f, 7.6f, ink)
                oval(68.2f, 33.5f, 2.15f, 2.15f, Color.White)
                path(null, ink, 2.9f) { moveTo(42f, 50f); quadraticTo(49f, 56f, 58f, 48f) }
            }
            FrogChoice.CURIOUS -> {
                oval(29f, 36f, 10.75f, 10.75f, Color(0xFFFFFDF0), ink)
                oval(30.5f, 35.5f, 7f, 8f, ink)
                oval(28.7f, 32.5f, 2.15f, 2.15f, Color.White)
                oval(71f, 36f, 10.75f, 10.75f, Color(0xFFFFFDF0), ink)
                oval(74f, 35.5f, 5f, 6f, ink)
                oval(72.2f, 32.5f, 2.15f, 2.15f, Color.White)
                path(null, ink, 2.7f) { moveTo(45f, 51f); quadraticTo(50f, 49f, 54f, 51f) }
                path(null, ink, 2.6f) { moveTo(63f, 23f); quadraticTo(70f, 18f, 76f, 22f) }
            }
            FrogChoice.GRUMPY -> {
                oval(29f, 36f, 10.75f, 10.75f, Color(0xFFFFFDF0), ink)
                oval(30f, 38.5f, 5f, 6f, ink)
                oval(28.2f, 35.5f, 2.15f, 2.15f, Color.White)
                oval(71f, 36f, 10.75f, 10.75f, Color(0xFFFFFDF0), ink)
                oval(70f, 38.5f, 5f, 6f, ink)
                oval(68.2f, 35.5f, 2.15f, 2.15f, Color.White)
                path(skin, null) {
                    moveTo(18f, 30f); quadraticTo(23f, 17f, 40f, 27f); lineTo(41f, 34f); close(); moveTo(82f, 30f)
                    quadraticTo(77f, 17f, 60f, 27f); lineTo(59f, 34f); close()
                }
                path(null, ink, 3.5f) { moveTo(18f, 28f); lineTo(40f, 34f); moveTo(82f, 28f); lineTo(60f, 34f) }
                path(null, ink, 2.8f) { moveTo(43f, 53f); quadraticTo(50f, 47f, 57f, 53f) }
            }
            FrogChoice.SURPRISE -> {
                oval(29f, 36f, 10.75f, 10.75f, Color(0xFFFFFDF0), ink)
                oval(29f, 36.5f, 4.2f, 5.1f, ink)
                oval(27.2f, 33.5f, 2.15f, 2.15f, Color.White)
                oval(71f, 36f, 10.75f, 10.75f, Color(0xFFFFFDF0), ink)
                oval(71f, 36.5f, 4.2f, 5.1f, ink)
                oval(69.2f, 33.5f, 2.15f, 2.15f, Color.White)
                oval(50f, 51f, 4.2f, 5.2f, Color(0xFF402F3C), ink)
                path(null, Color(0xFFF67968), 1.9f) { moveTo(49f, 53f); lineTo(51f, 53f) }
            }
            FrogChoice.LOVE -> {
                oval(29f, 36f, 10.75f, 10.75f, Color(0xFFFFFDF0), ink)
                path(Color(0xFFE74969), null) {
                    moveTo(29f, 43f); cubicTo(11f, 32f, 25f, 25f, 29f, 33f); cubicTo(33f, 25f, 47f, 32f, 29f, 43f)
                    close()
                }
                oval(71f, 36f, 10.75f, 10.75f, Color(0xFFFFFDF0), ink)
                path(Color(0xFFE74969), null) {
                    moveTo(71f, 43f); cubicTo(53f, 32f, 67f, 25f, 71f, 33f); cubicTo(75f, 25f, 89f, 32f, 71f, 43f)
                    close()
                }
                path(null, ink, 2.7f) { moveTo(39f, 49f); quadraticTo(46f, 55f, 50f, 49f); quadraticTo(54f, 55f, 61f, 49f) }
            }
            FrogChoice.CHEEKY -> {
                oval(29f, 36f, 10.75f, 10.75f, Color(0xFFFFFDF0), ink)
                oval(31f, 35.5f, 6.4f, 7.6f, ink)
                oval(29.2f, 32.5f, 2.15f, 2.15f, Color.White)
                path(null, ink, 4f) { moveTo(63f, 37f); quadraticTo(71f, 25f, 79f, 37f) }
                path(null, ink, 2.9f) { moveTo(40f, 49f); quadraticTo(46f, 54f, 57f, 49f) }
                path(Color(0xFFFA88AC), ink, 1.9f) {
                    moveTo(48f, 52f); quadraticTo(51f, 65f, 58f, 54f); lineTo(57f, 50f); close()
                }
                path(null, Color(0xFFA4495F), 1.1f) { moveTo(52f, 52f); lineTo(53f, 54f) }
            }
            else -> Unit
        }
    }

    private fun hat() {
        when (look[FrogPart.HAT]) {
            FrogChoice.SPROUT -> {
                path(null, ink, 2.5f) { moveTo(48f, 28f); quadraticTo(54f, 18f, 55f, 10f) }
                path(Color(0xFF98D84C)) {
                    moveTo(52f, 19f); quadraticTo(34f, 20f, 30f, 7f); quadraticTo(46f, 4f, 52f, 19f); close()
                }
                path(Color(0xFF60C68C)) {
                    moveTo(54f, 14f); quadraticTo(62f, 1f, 76f, 5f); quadraticTo(68f, 18f, 54f, 14f); close()
                }
                path(null, Color(0xFFDDF494), 1.6f) { moveTo(39f, 11f); lineTo(47f, 15f); moveTo(61f, 11f); lineTo(68f, 8f) }
            }
            FrogChoice.DAISY -> {
                path(Color(0xFFFFFDF0)) {
                    moveTo(70f, 12f); cubicTo(59f, -1f, 51f, 9f, 58f, 16f); cubicTo(42f, 18f, 53f, 31f, 61f, 26f)
                    cubicTo(61f, 40f, 76f, 35f, 74f, 26f); cubicTo(86f, 35f, 92f, 20f, 80f, 17f)
                    cubicTo(89f, 5f, 74f, 1f, 70f, 12f); close()
                }
                oval(69f, 20f, 6f, 6f, Color(0xFFFFCF59), ink, 1.9f)
                oval(67f, 18f, 1.8f, 1.8f, Color(0xFFFFFDF0))
            }
            FrogChoice.BEANIE -> {
                path(Color(0xFFF67968)) { moveTo(23f, 22f); cubicTo(26f, 1f, 63f, 0f, 70f, 20f); close() }
                path(null, Color(0xFFA4495F), 2.7f) {
                    moveTo(37f, 18f); quadraticTo(38f, 10f, 45f, 7f); moveTo(56f, 7f); quadraticTo(61f, 10f, 62f, 18f)
                }
                oval(46f, 6f, 4.3f, 4.3f, Color(0xFFFFF0BE), ink)
                path(Color(0xFFFFA657)) {
                    moveTo(21f, 19f); quadraticTo(46f, 14f, 73f, 19f); lineTo(73f, 25f)
                    quadraticTo(49f, 21f, 20f, 25f); close()
                }
                path(null, Color(0xFFFFDD9D), 1.4f) {
                    moveTo(29f, 20f); lineTo(29f, 23f); moveTo(38f, 19f); lineTo(38f, 22f); moveTo(47f, 19f)
                    lineTo(47f, 22f); moveTo(56f, 19f); lineTo(56f, 22f); moveTo(65f, 20f); lineTo(65f, 23f)
                }
            }
            FrogChoice.HEADPHONES -> {
                path(null, ink, 6f) { moveTo(10f, 44f); cubicTo(8f, -5f, 92f, -5f, 90f, 44f) }
                path(null, Color(0xFFFFA657)) { moveTo(10f, 44f); cubicTo(8f, -5f, 92f, -5f, 90f, 44f) }
                box(4f, 34f, 12f, 23f, 6f, Color(0xFFFFA657))
                box(84f, 34f, 12f, 23f, 6f, Color(0xFFFFA657))
                path(null, Color(0xFFFFE4AF), 2.5f) { moveTo(9f, 40f); lineTo(9f, 48f); moveTo(91f, 40f); lineTo(91f, 48f) }
            }
            FrogChoice.CAP -> {
                path(Color(0xFF648BDB)) {
                    moveTo(24f, 22f); quadraticTo(26f, 2f, 50f, 6f); quadraticTo(71f, 6f, 74f, 24f); close()
                }
                path(null, Color(0xFFACCDFB), 1.7f) { moveTo(50f, 7f); quadraticTo(58f, 9f, 60f, 21f) }
                oval(50f, 6f, 2.6f, 2.6f, Color(0xFFACCDFB), ink, 1.8f)
                path(Color(0xFFACCDFB)) {
                    moveTo(47f, 22f); quadraticTo(68f, 17f, 87f, 23f); quadraticTo(91f, 28f, 71f, 26f)
                    lineTo(47f, 24f); close()
                }
                path(Color(0xFFFFFDF0), null) {
                    moveTo(40f, 10.5f); lineTo(41.3f, 13.2f); lineTo(44.3f, 13.6f); lineTo(42.1f, 15.7f)
                    lineTo(42.6f, 18.6f); lineTo(40f, 17.3f); lineTo(37.4f, 18.6f); lineTo(37.9f, 15.7f)
                    lineTo(35.7f, 13.6f); lineTo(38.7f, 13.2f); close()
                }
            }
            FrogChoice.RIBBON -> {
                path(Color(0xFFFA88AC)) {
                    moveTo(70f, 15f); cubicTo(49f, -4f, 42f, 27f, 66f, 22f); cubicTo(83f, 43f, 101f, 12f, 77f, 15f)
                    close()
                }
                path(null, Color(0xFFA4495F), 2.4f) { moveTo(59f, 14f); lineTo(67f, 18f); moveTo(78f, 23f); lineTo(84f, 22f) }
                oval(72f, 19f, 5.2f, 5.2f, Color(0xFFFFCF59), ink)
                oval(71f, 17.5f, 1.3f, 1.3f, Color(0xFFFFFDF0))
            }
            FrogChoice.STRAW -> {
                path(Color(0xFFFFCF59)) {
                    moveTo(25f, 22f); lineTo(33f, 10f); quadraticTo(48f, 1f, 65f, 10f); lineTo(75f, 22f); close()
                }
                path(null, Color(0xFFF67968), 4.6f) { moveTo(29f, 18f); quadraticTo(48f, 12f, 70f, 18f) }
                path(Color(0xFFFFE997)) {
                    moveTo(14f, 25f); quadraticTo(13f, 17f, 48f, 17f); quadraticTo(87f, 17f, 86f, 25f)
                    quadraticTo(51f, 22f, 14f, 25f); close()
                }
                path(null, Color(0xFFFFA657), 1.6f) { moveTo(37f, 11f); lineTo(41f, 10f); moveTo(55f, 11f); lineTo(59f, 12f) }
            }
            FrogChoice.MUSHROOM -> {
                path(Color(0xFFEA655D)) {
                    moveTo(16f, 23f); cubicTo(17f, 11f, 32f, 3f, 50f, 3f); cubicTo(67f, 3f, 83f, 12f, 84f, 23f)
                    quadraticTo(51f, 16f, 16f, 23f); close()
                }
                oval(34f, 13f, 5.2f, 4.3f, Color(0xFFFFFDF0))
                oval(57f, 9f, 4.6f, 3.7f, Color(0xFFFFFDF0))
                oval(70f, 16f, 3.2f, 3.2f, Color(0xFFFFFDF0))
                path(Color(0xFFFFE2BA), ink, 1.8f) {
                    moveTo(16f, 22f); quadraticTo(50f, 15f, 84f, 22f); quadraticTo(77f, 26f, 50f, 25f)
                    quadraticTo(23f, 26f, 16f, 22f); close()
                }
            }
            FrogChoice.BERET -> {
                path(null, ink, 4.2f) { moveTo(37f, 9f); lineTo(34f, 4f) }
                path(Color(0xFFDF6075)) {
                    moveTo(20f, 24f); cubicTo(-2f, 12f, 57f, -4f, 72f, 14f); quadraticTo(79f, 20f, 69f, 22f)
                    quadraticTo(48f, 17f, 20f, 24f); close()
                }
                path(null, Color(0xFFFA88AC), 2.5f) { moveTo(25f, 15f); lineTo(34f, 12f) }
                path(null, Color(0xFFA4495F), 3f) { moveTo(23f, 24f); quadraticTo(42f, 18f, 66f, 21f) }
            }
            FrogChoice.WIZARD -> {
                path(Color(0xFF7156AB)) {
                    moveTo(29f, 22f); quadraticTo(40f, 2f, 59f, 3f); quadraticTo(65f, 4f, 70f, 9f); lineTo(56f, 10f)
                    lineTo(67f, 22f); close()
                }
                path(Color(0xFFAB94DE)) {
                    moveTo(14f, 24f); quadraticTo(17f, 18f, 47f, 17f); quadraticTo(76f, 16f, 81f, 23f)
                    quadraticTo(43f, 25f, 14f, 24f); close()
                }
                path(Color(0xFFFFCF59), null) {
                    moveTo(46f, 7.6f); lineTo(47.3f, 10.2f); lineTo(50.2f, 10.6f); lineTo(48.1f, 12.7f)
                    lineTo(48.6f, 15.6f); lineTo(46f, 14.2f); lineTo(43.4f, 15.6f); lineTo(43.9f, 12.7f)
                    lineTo(41.8f, 10.6f); lineTo(44.7f, 10.2f); close()
                }
                oval(54f, 15f, 1.4f, 1.4f, Color(0xFFFFFDF0))
            }
            FrogChoice.CROWN -> {
                path(Color(0xFFFFCF59)) {
                    moveTo(31f, 23f); lineTo(27f, 8f); lineTo(41f, 15f); lineTo(50f, 4f); lineTo(59f, 15f)
                    lineTo(73f, 8f); lineTo(69f, 23f); quadraticTo(50f, 20f, 31f, 23f); close()
                }
                path(null, Color(0xFFFFFDF0), 2.5f) { moveTo(33f, 19f); quadraticTo(50f, 17f, 67f, 19f) }
                oval(28f, 8f, 2.6f, 2.6f, Color(0xFFFFA657), ink, 1.7f)
                oval(50f, 5f, 2.8f, 2.8f, Color(0xFFFFA657), ink, 1.7f)
                oval(72f, 8f, 2.6f, 2.6f, Color(0xFFFFA657), ink, 1.7f)
                path(Color(0xFFF67968), ink, 1.6f) {
                    moveTo(50f, 12f); lineTo(54f, 17f); lineTo(50f, 22f); lineTo(46f, 17f); close()
                }
            }
            else -> Unit
        }
    }

    private fun glasses() {
        when (look[FrogPart.GLASSES]) {
            FrogChoice.ROUND -> {
                path(null, Color(0xFF402F3C), 3.1f) {
                    moveTo(43f, 36f); quadraticTo(50f, 31f, 57f, 36f); moveTo(15f, 36f); lineTo(11f, 36f)
                    moveTo(85f, 36f); lineTo(89f, 36f)
                }
                oval(29f, 36f, 14f, 14f, null, Color(0xFF402F3C), 3f)
                oval(71f, 36f, 14f, 14f, null, Color(0xFF402F3C), 3f)
                path(null, Color(0xFFFFFDF0), 1.7f) {
                    moveTo(18f, 32f); quadraticTo(20f, 27f, 25f, 26f); moveTo(60f, 32f)
                    quadraticTo(62f, 27f, 67f, 26f)
                }
            }
            FrogChoice.SQUARE -> {
                path(null, Color(0xFF402F3C), 3.1f) {
                    moveTo(43f, 36f); quadraticTo(50f, 31f, 57f, 36f); moveTo(15f, 36f); lineTo(11f, 36f)
                    moveTo(85f, 36f); lineTo(89f, 36f)
                }
                box(14f, 24f, 30f, 24f, 6f, null, Color(0xFF402F3C), 3.4f)
                box(56f, 24f, 30f, 24f, 6f, null, Color(0xFF402F3C), 3.4f)
                path(null, Color(0xFFFFFDF0), 1.8f) { moveTo(19f, 29f); lineTo(25f, 28f); moveTo(61f, 29f); lineTo(67f, 28f) }
            }
            FrogChoice.HEARTS -> {
                path(null, Color(0xFF402F3C), 3.1f) {
                    moveTo(43f, 36f); quadraticTo(50f, 31f, 57f, 36f); moveTo(15f, 36f); lineTo(11f, 36f)
                    moveTo(85f, 36f); lineTo(89f, 36f)
                }
                path(null, Color(0xFFA4495F), 5.1f) {
                    moveTo(29f, 51f); cubicTo(-7f, 31f, 24f, 17f, 29f, 26f); cubicTo(35f, 17f, 64f, 31f, 29f, 51f)
                    close(); moveTo(71f, 51f); cubicTo(36f, 31f, 65f, 17f, 71f, 26f)
                    cubicTo(77f, 17f, 108f, 31f, 71f, 51f); close()
                }
                path(null, Color(0xFFFA88AC), 2.7f) {
                    moveTo(29f, 51f); cubicTo(-7f, 31f, 24f, 17f, 29f, 26f); cubicTo(35f, 17f, 64f, 31f, 29f, 51f)
                    close(); moveTo(71f, 51f); cubicTo(36f, 31f, 65f, 17f, 71f, 26f)
                    cubicTo(77f, 17f, 108f, 31f, 71f, 51f); close()
                }
            }
            FrogChoice.GOGGLES -> {
                path(null, Color(0xFF402F3C), 3.1f) {
                    moveTo(43f, 36f); quadraticTo(50f, 31f, 57f, 36f); moveTo(15f, 36f); lineTo(11f, 36f)
                    moveTo(85f, 36f); lineTo(89f, 36f)
                }
                box(12f, 23f, 33f, 26f, 10f, null, ink, 6f)
                box(55f, 23f, 33f, 26f, 10f, null, ink, 6f)
                box(12f, 23f, 33f, 26f, 10f, null, Color(0xFF55CDE5), 3f)
                box(55f, 23f, 33f, 26f, 10f, null, Color(0xFF55CDE5), 3f)
                path(null, Color(0xFFFFFDF0), 1.7f) {
                    moveTo(18f, 32f); quadraticTo(20f, 27f, 25f, 26f); moveTo(60f, 32f)
                    quadraticTo(62f, 27f, 67f, 26f)
                }
            }
            FrogChoice.MONOCLE -> {
                path(null, Color(0xFF402F3C), 3.5f) { moveTo(85f, 38f); quadraticTo(97f, 54f, 76f, 64f) }
                path(null, Color(0xFFFFCF59), 1.9f) { moveTo(85f, 38f); quadraticTo(97f, 54f, 76f, 64f) }
                oval(71f, 36f, 14f, 14f, null, Color(0xFF402F3C), 5f)
                oval(71f, 36f, 14f, 14f, null, Color(0xFFFFCF59), 3f)
                path(null, Color(0xFFFFFDF0), 2f) { moveTo(61f, 32f); quadraticTo(63f, 28f, 68f, 27f) }
            }
            else -> Unit
        }
    }

    private fun neckwear() {
        when (look[FrogPart.NECKWEAR]) {
            FrogChoice.BOWTIE -> {
                path(Color(0xFFF67968)) {
                    moveTo(50f, 63f); cubicTo(27f, 47f, 27f, 78f, 50f, 68f); cubicTo(73f, 78f, 73f, 47f, 50f, 63f)
                    close()
                }
                path(null, Color(0xFFA4495F), 1.9f) { moveTo(39f, 63f); lineTo(45f, 65f); moveTo(55f, 65f); lineTo(61f, 63f) }
                oval(50f, 65f, 4.4f, 4.4f, Color(0xFFFFCF59), ink, 1.7f)
            }
            FrogChoice.SCARF -> {
                path(Color(0xFFFFA657)) {
                    moveTo(58f, 62f); quadraticTo(70f, 64f, 77f, 73f); lineTo(65f, 76f); lineTo(54f, 65f); close()
                }
                path(null, Color(0xFFFFF1AB), 2.5f) { moveTo(65f, 68f); lineTo(70f, 66f); moveTo(69f, 72f); lineTo(73f, 70f) }
                path(Color(0xFFF67968)) {
                    moveTo(30f, 58f); quadraticTo(50f, 64f, 70f, 58f); lineTo(69f, 65f)
                    quadraticTo(50f, 72f, 31f, 65f); close()
                }
                path(null, Color(0xFFFFE59B), 2f) { moveTo(37f, 63f); lineTo(46f, 65f); moveTo(59f, 64f); lineTo(64f, 63f) }
            }
            FrogChoice.BELL -> {
                path(null, Color(0xFF26827C), 3f) { moveTo(32f, 59f); quadraticTo(50f, 70f, 68f, 59f) }
                oval(50f, 68f, 6.8f, 6.8f, Color(0xFFFFCF59), ink)
                oval(48f, 66f, 1.8f, 1.8f, Color(0xFFFFFDF0))
                path(null, ink, 1.6f) { moveTo(48f, 70f); lineTo(52f, 70f); moveTo(50f, 71f); lineTo(50f, 74f) }
            }
            FrogChoice.PEARLS -> {
                oval(32f, 60f, 3.5f, 3.5f, Color(0xFFFFFDF0), ink, 1.4f)
                oval(38f, 63f, 3.5f, 3.5f, Color(0xFFFFFDF0), ink, 1.4f)
                oval(44f, 65f, 3.5f, 3.5f, Color(0xFFFFFDF0), ink, 1.4f)
                oval(50f, 66f, 3.5f, 3.5f, Color(0xFFFFFDF0), ink, 1.4f)
                oval(56f, 65f, 3.5f, 3.5f, Color(0xFFFFFDF0), ink, 1.4f)
                oval(62f, 63f, 3.5f, 3.5f, Color(0xFFFFFDF0), ink, 1.4f)
                oval(68f, 60f, 3.5f, 3.5f, Color(0xFFFFFDF0), ink, 1.4f)
                oval(50f, 67f, 4.9f, 4.9f, Color(0xFFFA88AC), ink, 1.6f)
                oval(49f, 65f, 1.6f, 1.6f, Color(0xFFFFFDF0))
            }
            FrogChoice.BANDANA -> {
                path(Color(0xFF648BDB)) {
                    moveTo(30f, 58f); quadraticTo(50f, 64f, 70f, 58f); lineTo(63f, 67f); lineTo(50f, 75f)
                    lineTo(37f, 67f); close()
                }
                path(null, Color(0xFFACCDFB), 2f) { moveTo(40f, 64f); lineTo(50f, 71f); lineTo(60f, 64f) }
                path(Color(0xFFFFFDF0), null) {
                    moveTo(50f, 61.7f); lineTo(51f, 63.7f); lineTo(53.1f, 64f); lineTo(51.6f, 65.5f)
                    lineTo(51.9f, 67.7f); lineTo(50f, 66.7f); lineTo(48.1f, 67.7f); lineTo(48.4f, 65.5f)
                    lineTo(46.9f, 64f); lineTo(49f, 63.7f); close()
                }
            }
            else -> Unit
        }
    }
}
