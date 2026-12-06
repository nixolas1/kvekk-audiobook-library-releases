package app.mybooks.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import app.mybooks.DistributionChannel
import app.mybooks.R
import kotlin.math.min

internal class FrogGameArtwork(val logo: Painter, val headphones: Painter, val play: Painter,
    val pause: Painter, val sources: List<Painter>)

/** Resolve bundled artwork once during composition, never while advancing/drawing a frame. */
@Composable internal fun frogGameArtwork() = FrogGameArtwork(
    painterResource(R.drawable.ic_kvekk), rememberVectorPainter(Icons.Rounded.Headphones),
    rememberVectorPainter(Icons.Rounded.PlayArrow), rememberVectorPainter(Icons.Rounded.Pause),
    listOfNotNull(
        R.drawable.source_logo_libby,
        R.drawable.source_logo_audible,
        R.drawable.source_logo_librivox,
        R.drawable.source_logo_goodreads,
        R.drawable.source_logo_openlibrary,
        DistributionChannel.audiobookBayLogoRes(),
    ).map { painterResource(it) },
)

internal fun DrawScope.drawGamePainter(painter: Painter, origin: Offset, bounds: Size, tint: Color? = null) {
    val intrinsic = painter.intrinsicSize
    val fitted = if (intrinsic.width > 0f && intrinsic.height > 0f) {
        val scale = min(bounds.width / intrinsic.width, bounds.height / intrinsic.height)
        Size(intrinsic.width * scale, intrinsic.height * scale)
    } else bounds
    translate(origin.x + (bounds.width - fitted.width) / 2f, origin.y + (bounds.height - fitted.height) / 2f) {
        with(painter) { draw(fitted, colorFilter = tint?.let { ColorFilter.tint(it) }) }
    }
}

internal fun DrawScope.drawGameToken(obstacle: FrogObstacle, origin: Offset, bounds: Size,
    art: FrogGameArtwork, frog: StoryFrogPalette, wood: Color, leaves: Color) {
    val w = bounds.width; val h = bounds.height
    translate(origin.x, origin.y) {
        if (obstacle.kind == FrogHazard.FLYING) {
            // The full outlined body is the collision silhouette, including the wing lobes.
            drawRoundRect(wood, size = bounds, cornerRadius = CornerRadius(w * .3f))
            drawOval(leaves, Offset(w * .08f, h * .06f), Size(w * .40f, h * .7f))
            drawOval(frog.belly, Offset(w * .52f, h * .06f), Size(w * .40f, h * .7f))
            drawOval(frog.accent, Offset(w * .35f, h * .25f), Size(w * .3f, h * .68f))
            drawCircle(frog.ink, w * .04f, Offset(w * .42f, h * .7f))
            drawCircle(frog.ink, w * .04f, Offset(w * .59f, h * .7f))
            return@translate
        }
        drawRoundRect(wood, size = bounds, cornerRadius = CornerRadius(w * .13f))
        drawRoundRect(frog.belly, Offset(w * .07f, h * .05f), Size(w * .86f, h * .90f), CornerRadius(w * .09f))
        val inner = Offset(w * .13f, h * .18f)
        val innerSize = Size(w * .74f, h * .64f)
        when (obstacle.kind) {
            FrogHazard.APP_ICON -> drawGamePainter(art.headphones, inner, innerSize, frog.accent)
            FrogHazard.PLAYER_ICON -> drawGamePainter(if (obstacle.variant % 2 == 0) art.play else art.pause, inner, innerSize, wood)
            FrogHazard.LOGO -> drawGamePainter(art.logo, inner, innerSize, wood)
            FrogHazard.SOURCE_ICON -> drawGamePainter(art.sources[(obstacle.variant / FrogHazard.entries.size) % art.sources.size], inner, innerSize)
            FrogHazard.BOOK -> {
                drawRect(leaves, Offset(w * .12f, h * .08f), Size(w * .74f, h * .75f))
                drawLine(wood, Offset(w * .28f, h * .08f), Offset(w * .28f, h * .84f), w * .05f)
                repeat(3) { line -> drawLine(wood, Offset(w * .18f, h * (.86f + line * .025f)), Offset(w * .82f, h * (.86f + line * .025f)), h * .012f) }
            }
            FrogHazard.BOOK_COVER -> {
                // Authored miniature landscape covers, unrelated to the listener's library.
                drawRect(if (obstacle.variant % 2 == 0) leaves else frog.accent, Offset(w * .12f, h * .08f), Size(w * .76f, h * .84f))
                drawCircle(frog.belly, w * .14f, Offset(w * .65f, h * .28f))
                drawPath(Path().apply { moveTo(w * .12f, h * .81f); lineTo(w * .42f, h * .42f); lineTo(w * .65f, h * .68f); lineTo(w * .88f, h * .52f); lineTo(w * .88f, h * .91f); lineTo(w * .12f, h * .91f); close() }, wood)
                drawLine(frog.belly, Offset(w * .25f, h * .18f), Offset(w * .62f, h * .18f), h * .025f)
            }
            else -> Unit
        }
    }
}
