package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable

/** Measures the artwork itself: square audio editions and portrait book jackets retain their shape. */
@Composable internal fun NaturalCover(title: String, url: String?, modifier: Modifier = Modifier, maxHeight: Dp = 176.dp, onImageLoaded: ((Drawable) -> Unit)? = null) {
    val context = LocalContext.current
    val loaded = rememberUpdatedState(onImageLoaded)
    val model = remember(url, onImageLoaded != null) {
        if (onImageLoaded == null) url else ImageRequest.Builder(context).data(url).allowHardware(false).build()
    }
    var failed by remember(url) { mutableStateOf(false) }
    var ratio by remember(url) { mutableFloatStateOf(.75f) }
    // A plain Box plus a measuring modifier: same sizing as BoxWithConstraints without a subcomposition per lazy item.
    val sizing = Modifier.layout { measurable, constraints ->
        val maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth.toDp() else Dp.Infinity
        val width = minOf(maxWidth, maxHeight * ratio)
        val height = width / ratio
        val w = width.roundToPx().coerceIn(constraints.minWidth, constraints.maxWidth)
        val h = height.roundToPx().coerceIn(constraints.minHeight, constraints.maxHeight)
        val placeable = measurable.measure(Constraints.fixed(w, h))
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
    Box(modifier) {
        if (url.isNullOrBlank() || failed) Cover(title, null, sizing)
        else AsyncImage(model = model, contentDescription = "$title cover", contentScale = ContentScale.Fit,
            modifier = sizing.clip(RoundedCornerShape(8.dp)),
            onError = { failed = true },
            onSuccess = { state ->
                val image = state.result.drawable
                loaded.value?.invoke(image)
                if (image.intrinsicWidth > 0 && image.intrinsicHeight > 0) ratio = (image.intrinsicWidth.toFloat() / image.intrinsicHeight).coerceIn(.4f, 2f)
            })
    }
}

/** Sample the already decoded, small mini-player image. Ignore print and near-black margins. */
internal fun playerArtworkTint(drawable: Drawable): Color? {
    val bitmap = (drawable as? BitmapDrawable)?.bitmap ?: return null
    if (bitmap.config == android.graphics.Bitmap.Config.HARDWARE || bitmap.isRecycled) return null
    var red = 0f
    var green = 0f
    var blue = 0f
    var weights = 0f
    for (y in 0 until 12) for (x in 0 until 12) {
        val pixel = bitmap.getPixel((x * bitmap.width / 12).coerceAtMost(bitmap.width - 1),
            (y * bitmap.height / 12).coerceAtMost(bitmap.height - 1))
        val r = android.graphics.Color.red(pixel) / 255f
        val g = android.graphics.Color.green(pixel) / 255f
        val b = android.graphics.Color.blue(pixel) / 255f
        val high = maxOf(r, g, b)
        val low = minOf(r, g, b)
        val weight = (high - low) * android.graphics.Color.alpha(pixel) / 255f
        if (high > .12f && weight > .08f) {
            red += r * weight; green += g * weight; blue += b * weight; weights += weight
        }
    }
    return if (weights > 0f) Color(red / weights, green / weights, blue / weights) else null
}
