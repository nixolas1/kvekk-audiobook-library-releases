package app.mybooks.ui

import android.provider.Settings
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/** The squat, square-eyed frog stays the same at navigation and landscape sizes. */
@Composable internal fun FrogArtwork(
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.primary,
    contentDescription: String? = null,
    playful: Boolean = false,
    outlined: Boolean = false,
) {
    Canvas(if (contentDescription == null) modifier else modifier.semantics { this.contentDescription = contentDescription }) {
        val side = minOf(size.width, size.height)
        drawFrog(Offset((size.width - side) / 2, (size.height - side) / 2), side, tint, if (playful) .03f else 0f, outlined)
    }
}

internal fun DrawScope.drawFrog(origin: Offset, width: Float, tint: Color, lift: Float = 0f, outlined: Boolean = false) {
    translate(origin.x, origin.y - width * lift) {
        scale(width / 100f, width / 100f, Offset.Zero) {
            val frog = Path().apply {
                fillType = PathFillType.EvenOdd
                moveTo(8f, 83f); cubicTo(3f, 77f, 0f, 70f, 5f, 64f)
                cubicTo(10f, 58f, 17f, 59f, 24f, 63f)
                cubicTo(17f, 55f, 18f, 47f, 24f, 42f)
                cubicTo(18f, 34f, 20f, 22f, 29f, 20f)
                cubicTo(39f, 17f, 43f, 24f, 44f, 30f)
                cubicTo(49f, 29f, 54f, 29f, 59f, 30f)
                cubicTo(60f, 23f, 66f, 18f, 73f, 20f)
                cubicTo(83f, 22f, 85f, 34f, 79f, 42f)
                cubicTo(86f, 48f, 85f, 57f, 79f, 63f)
                cubicTo(87f, 59f, 94f, 59f, 98f, 65f)
                cubicTo(103f, 73f, 94f, 83f, 85f, 91f)
                lineTo(94f, 91f); cubicTo(102f, 91f, 102f, 99f, 94f, 99f)
                lineTo(8f, 99f); cubicTo(0f, 99f, 0f, 91f, 8f, 91f)
                lineTo(16f, 91f); close()
                if (!outlined) {
                    addRect(androidx.compose.ui.geometry.Rect(28f, 28f, 36f, 36f))
                    addRect(androidx.compose.ui.geometry.Rect(68f, 28f, 76f, 36f))
                }
            }
            if (outlined) {
                // At the 22dp tab size, 10 units × .9 inset scale gives a 1.98dp stroke.
                // Keep the eye marks separate: stroking their tiny cutouts fills them in.
                scale(.9f, .9f, Offset(50f, 50f)) {
                    drawPath(frog, tint, style = androidx.compose.ui.graphics.drawscope.Stroke(
                        width = 10f,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                        join = androidx.compose.ui.graphics.StrokeJoin.Round,
                    ))
                    drawRect(tint, Offset(29.25f, 29.25f), androidx.compose.ui.geometry.Size(5.5f, 5.5f))
                    drawRect(tint, Offset(69.25f, 29.25f), androidx.compose.ui.geometry.Size(5.5f, 5.5f))
                }
            } else {
                drawPath(frog, tint)
            }
        }
    }
}

/** Observe the system setting so changing Remove animations takes effect without restarting. */
@Composable internal fun rememberFrogMotionAllowed(): Boolean {
    val resolver = LocalContext.current.contentResolver
    fun enabled() = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    var allowed by remember(resolver) { mutableStateOf(enabled()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { allowed = enabled() }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return allowed
}

internal data class StoryFrogPalette(
    val body: Color, val belly: Color, val ink: Color, val cheek: Color, val accent: Color,
    val foliage: Color = body,
    val wood: Color = ink,
    val water: Color = Color(0xFF8EACA0),
)
internal enum class StoryFrogPose { Sitting, Hopping, Reading, Curious }

@Composable internal fun storyFrogPalette(): StoryFrogPalette = if (MaterialTheme.colorScheme.isDark) {
    // Forest materials stay in shadow; the frogs and small amber details catch the light.
    StoryFrogPalette(
        Color(0xFF8D9B68), Color(0xFFD6BE8B), Color(0xFF30291F),
        Color(0xFFBA795F), Color(0xFFC99653),
        foliage = Color(0xFF566346), wood = Color(0xFF806347), water = Color(0xFF344D48),
    )
} else {
    StoryFrogPalette(Color(0xFF8D9C64), Color(0xFFF6E4BA), Color(0xFF443B2D), Color(0xFFC97D67), Color(0xFFC99B54))
}

/** A side-view listening companion. Its square pupil is the small link to the navigation mark. */
internal fun DrawScope.drawStoryFrog(
    origin: Offset,
    width: Float,
    palette: StoryFrogPalette,
    pose: StoryFrogPose = StoryFrogPose.Sitting,
    facingRight: Boolean = true,
    jumpProgress: Float = 0f,
    headphones: Boolean = pose == StoryFrogPose.Hopping,
) {
    val hopping = pose == StoryFrogPose.Hopping
    translate(origin.x + if (facingRight) 0f else width, origin.y) {
        scale(if (facingRight) width / 100f else -width / 100f, width / 100f, Offset.Zero) {
            val p = palette
            // Far limbs sit behind the round haunch and warm belly.
            drawOval(p.body.copy(alpha = .72f), Offset(48f, 76f), androidx.compose.ui.geometry.Size(30f, 13f))
            val backFoot = if (hopping) Offset(3f, 82f - jumpProgress * 5f) else Offset(12f, 91f)
            drawOval(p.body, backFoot, androidx.compose.ui.geometry.Size(34f, 8f))
            val body = Path().apply {
                moveTo(48f, 39f); cubicTo(27f, 35f, 12f, 52f, 16f, 74f)
                cubicTo(17f, 91f, 39f, 97f, 60f, 90f)
                cubicTo(79f, 84f, 81f, 58f, 68f, 44f); close()
            }
            drawPath(body, p.body)
            drawOval(p.belly, Offset(43f, 52f), androidx.compose.ui.geometry.Size(30f, 36f))
            drawOval(p.body, Offset(13f, 66f), androidx.compose.ui.geometry.Size(35f, 28f))
            drawArc(p.ink.copy(alpha = .24f), -130f, 126f, false, Offset(21f, 72f), androidx.compose.ui.geometry.Size(20f, 16f), style = androidx.compose.ui.graphics.drawscope.Stroke(1.2f))
            // A single filled contour joins the calf to the foot, including in the airborne pose.
            val nearLeg = Path().apply {
                if (hopping) {
                    moveTo(62f, 70f)
                    cubicTo(72f, 70f, 77f, 76f, 73f, 81f)
                    cubicTo(78f, 81f, 85f, 81f, 88f, 83f)
                    cubicTo(90f, 84f, 90f, 88f, 85f, 89f)
                    lineTo(65f, 89f)
                    cubicTo(60f, 89f, 58f, 85f, 62f, 82f)
                    lineTo(65f, 79f); quadraticTo(60f, 76f, 62f, 70f)
                } else {
                    moveTo(62f, 77f)
                    cubicTo(72f, 76f, 75f, 84f, 69f, 90f)
                    cubicTo(74f, 90f, 80f, 90f, 83f, 92f)
                    cubicTo(85f, 93f, 85f, 97f, 80f, 98f)
                    lineTo(61f, 98f)
                    cubicTo(55f, 98f, 53f, 94f, 57f, 91f)
                    lineTo(60f, 88f); quadraticTo(63f, 84f, 62f, 77f)
                }
                close()
            }
            drawPath(nearLeg, p.body)
            // Eye humps and the projecting muzzle are deliberately asymmetrical.
            drawOval(p.body, Offset(42f, 18f), androidx.compose.ui.geometry.Size(17f, 24f))
            drawOval(p.body, Offset(58f, 13f), androidx.compose.ui.geometry.Size(23f, 31f))
            val head = Path().apply {
                moveTo(44f, 29f); cubicTo(52f, 22f, 73f, 25f, 80f, 33f)
                cubicTo(87f, 34f, 96f, 33f, 97f, 42f)
                cubicTo(98f, 52f, 80f, 58f, 62f, 54f)
                cubicTo(44f, 53f, 37f, 42f, 44f, 29f); close()
            }
            drawPath(head, p.body)
            // Both eyes glance toward the muzzle; the far eye stays smaller and behind the near eye.
            drawOval(p.belly, Offset(48f, 22f), androidx.compose.ui.geometry.Size(8f, 12f))
            drawRoundRect(p.ink, Offset(52f, 25f), androidx.compose.ui.geometry.Size(3f, 5f), androidx.compose.ui.geometry.CornerRadius(.6f))
            drawOval(p.belly, Offset(63f, 20f), androidx.compose.ui.geometry.Size(12f, 17f))
            drawRoundRect(p.ink, Offset(69f, 25f), androidx.compose.ui.geometry.Size(5f, 7f), androidx.compose.ui.geometry.CornerRadius(.8f))
            drawCircle(p.ink, 1.1f, Offset(89f, 38f))
            drawOval(p.cheek.copy(alpha = .75f), Offset(56f, 42f), androidx.compose.ui.geometry.Size(10f, 6f))
            val smile = Path().apply { moveTo(69f, 46f); cubicTo(77f, 51f, 87f, 49f, 91f, 44f) }
            drawPath(smile, p.ink, style = androidx.compose.ui.graphics.drawscope.Stroke(1.35f, cap = androidx.compose.ui.graphics.StrokeCap.Round))
            val hand = when (pose) {
                StoryFrogPose.Hopping -> Offset(84f, 60f)
                StoryFrogPose.Reading -> Offset(82f, 66f)
                StoryFrogPose.Curious -> Offset(86f, 55f)
                else -> Offset(70f, 78f)
            }
            val arm = Path().apply { moveTo(59f, 60f); quadraticTo(65f, 76f, hand.x, hand.y) }
            drawPath(arm, p.body, style = androidx.compose.ui.graphics.drawscope.Stroke(8f, cap = androidx.compose.ui.graphics.StrokeCap.Round))
            drawLine(p.ink.copy(alpha = .25f), hand + Offset(-3f, 1f), hand + Offset(1f, 3f), 1f)
            if (headphones) {
                val band = Path().apply { moveTo(42f, 39f); cubicTo(34f, 7f, 66f, 4f, 77f, 19f) }
                drawPath(band, p.ink, style = androidx.compose.ui.graphics.drawscope.Stroke(4f, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                drawRoundRect(p.accent, Offset(34f, 35f), androidx.compose.ui.geometry.Size(11f, 18f), androidx.compose.ui.geometry.CornerRadius(5f))
                drawLine(p.ink, Offset(38f, 39f), Offset(38f, 49f), 1.4f)
            }
        }
    }
}
