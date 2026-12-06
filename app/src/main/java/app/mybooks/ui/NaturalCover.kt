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

/** Measures the artwork itself: square audio editions and portrait book jackets retain their shape. */
@Composable internal fun NaturalCover(title: String, url: String?, modifier: Modifier = Modifier, maxHeight: Dp = 176.dp) {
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
        else AsyncImage(model = url, contentDescription = "$title cover", contentScale = ContentScale.Fit,
            modifier = sizing.clip(RoundedCornerShape(8.dp)),
            onError = { failed = true },
            onSuccess = { state ->
                val image = state.result.drawable
                if (image.intrinsicWidth > 0 && image.intrinsicHeight > 0) ratio = (image.intrinsicWidth.toFloat() / image.intrinsicHeight).coerceIn(.4f, 2f)
            })
    }
}
