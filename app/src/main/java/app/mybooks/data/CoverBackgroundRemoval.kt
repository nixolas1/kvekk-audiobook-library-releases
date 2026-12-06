package app.mybooks.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/** Local cover processing. Selection/refinement never modifies the original bitmap. */
object CoverBackgroundRemoval {
    private const val SIDE = 512
    private val mutex = Mutex()
    data class Point(val x: Float, val y: Float)
    enum class Brush { Keep, Remove }
    /** Radius is a fraction of the shorter original image dimension. */
    data class Stroke(val brush: Brush, val points: List<Point>, val radius: Float = .025f)
    sealed class Failure(val userMessage: String, val retryable: Boolean, cause: Throwable? = null) : Exception(userMessage, cause)
    class SelectionRequired : Failure("Mark the subject with Keep, then choose Refine edges.", false)
    class UnsuitableArtwork : Failure("No clear selection was found. Add Keep and Remove marks, then refine again.", false)
    class ProcessingFailed(cause: Throwable) : Failure("Could not refine this selection. Adjust your Keep and Remove marks, or undo the change.", true, cause)

    fun flatPreview(source: Bitmap): Bitmap? { validateSource(source); return FlatCoverBackground.removeBackground(source) }
    /** Only retired downloaded models live here; saved cover overrides use a separate directory. */
    internal fun removeRetiredModels(context: Context) {
        File(context.filesDir, "cover-cutout-model").deleteRecursively()
    }

    /** Real GrabCut refinement with hard Keep/Remove marks, available without model/network. */
    suspend fun refine(source: Bitmap, current: Bitmap?, strokes: List<Stroke>): Bitmap = withContext(Dispatchers.Default) {
        validateSource(source)
        require(current == null || (!current.isRecycled && current.width == source.width && current.height == source.height))
        require(strokes.isNotEmpty())
        strokes.forEach { stroke ->
            require(stroke.points.isNotEmpty() && stroke.radius.isFinite() && stroke.radius in .005f.. .15f)
            stroke.points.forEach(::validatePoint)
        }
        if (current == null && strokes.none { it.brush == Brush.Keep }) throw SelectionRequired()
        mutex.withLock {
            coroutineContext.ensureActive()
            val scale = min(1f, SIDE.toFloat() / maxOf(source.width, source.height))
            val w = maxOf(2, (source.width * scale).roundToInt()); val h = maxOf(2, (source.height * scale).roundToInt())
            val image = Bitmap.createScaledBitmap(source, w, h, true)
            val pixels = IntArray(w * h); image.getPixels(pixels, 0, w, 0, 0, w, h)
            if (image !== source) image.recycle()
            val mask = ByteArray(w * h) { 2 }
            if (current != null) {
                val small = Bitmap.createScaledBitmap(current, w, h, true)
                val seed = IntArray(w * h); small.getPixels(seed, 0, w, 0, 0, w, h)
                if (small !== current) small.recycle()
                for (i in seed.indices) mask[i] = if (Color.alpha(seed[i]) >= 128) 3 else 2
            }
            // Definite perimeter background unless an explicit Keep stroke overrides it.
            for (px in 0 until w) { mask[px] = 0; mask[(h - 1) * w + px] = 0 }
            for (py in 0 until h) { mask[py * w] = 0; mask[py * w + w - 1] = 0 }
            for (stroke in strokes) paint(mask, w, h, stroke)
            if (mask.none { it == 1.toByte() || it == 3.toByte() } || mask.none { it == 0.toByte() || it == 2.toByte() }) throw UnsuitableArtwork()
            val refined = try {
                NativeGrabCut.segment(w, h, pixels, mask, 3)
            } catch (failure: Exception) { throw ProcessingFailed(failure) }
                catch (failure: LinkageError) { throw ProcessingFailed(failure) }
            coroutineContext.ensureActive()
            val alpha = FloatArray(refined.size) { if (refined[it] == 1.toByte() || refined[it] == 3.toByte()) 1f else 0f }
            if (alpha.none { it > 0f } || alpha.all { it > 0f }) throw UnsuitableArtwork()
            applyMask(source, alpha, w, h)
        }
    }

    private suspend fun paint(mask: ByteArray, w: Int, h: Int, stroke: Stroke) {
        val radius = maxOf(1f, stroke.radius * min(w, h))
        val label: Byte = if (stroke.brush == Brush.Keep) 1 else 0
        fun dot(x: Float, y: Float) {
            val left = maxOf(0, (x - radius).toInt()); val right = minOf(w - 1, ceil(x + radius).toInt())
            val top = maxOf(0, (y - radius).toInt()); val bottom = minOf(h - 1, ceil(y + radius).toInt())
            for (py in top..bottom) for (px in left..right) if ((px - x) * (px - x) + (py - y) * (py - y) <= radius * radius) mask[py * w + px] = label
        }
        var last = stroke.points.first(); dot(last.x * (w - 1), last.y * (h - 1))
        for (pointIndex in 1 until stroke.points.size) {
            coroutineContext.ensureActive()
            val point = stroke.points[pointIndex]
            val dx = (point.x - last.x) * (w - 1); val dy = (point.y - last.y) * (h - 1)
            val steps = maxOf(1, ceil(hypot(dx, dy) / maxOf(1f, radius / 2)).toInt())
            for (step in 1..steps) { val t = step.toFloat() / steps; dot((last.x + (point.x - last.x) * t) * (w - 1), (last.y + (point.y - last.y) * t) * (h - 1)) }
            last = point
        }
    }
    private fun validateSource(source: Bitmap) { require(!source.isRecycled && source.width in 2..4096 && source.height in 2..4096 && source.width.toLong() * source.height <= 8_388_608) }
    private fun validatePoint(point: Point) { require(point.x.isFinite() && point.y.isFinite() && point.x in 0f..1f && point.y in 0f..1f) }

    private suspend fun applyMask(source: Bitmap, mask: FloatArray, w: Int, h: Int): Bitmap {
        val pixels = IntArray(source.width * source.height); source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        for (y in 0 until source.height) {
            coroutineContext.ensureActive()
            val fy = ((y + .5f) * h / source.height - .5f).coerceIn(0f, h - 1f)
            val y0 = fy.toInt(); val y1 = minOf(y0 + 1, h - 1); val dy = fy - y0
            for (x in 0 until source.width) {
                val fx = ((x + .5f) * w / source.width - .5f).coerceIn(0f, w - 1f)
                val x0 = fx.toInt(); val x1 = minOf(x0 + 1, w - 1); val dx = fx - x0
                val top = mask[y0 * w + x0] * (1 - dx) + mask[y0 * w + x1] * dx
                val bottom = mask[y1 * w + x0] * (1 - dx) + mask[y1 * w + x1] * dx
                val i = y * source.width + x
                val alpha = (Color.alpha(pixels[i]) * (top * (1 - dy) + bottom * dy)).roundToInt().coerceIn(0, 255)
                pixels[i] = (pixels[i] and 0x00ffffff) or (alpha shl 24)
            }
        }
        if (pixels.none { Color.alpha(it) >= 16 }) throw UnsuitableArtwork()
        return Bitmap.createBitmap(pixels, source.width, source.height, Bitmap.Config.ARGB_8888)
    }
}
