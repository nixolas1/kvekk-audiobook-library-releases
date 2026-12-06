package app.mybooks.data

import android.graphics.Bitmap
import kotlin.math.abs

/** A conservative color key for graphic covers, before the downloaded subject model. */
internal object FlatCoverBackground {
    fun removeBackground(source: Bitmap): Bitmap? {
        val pixels = IntArray(source.width * source.height)
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        val output = cutoutPixels(pixels, source.width, source.height) ?: return null
        return Bitmap.createBitmap(output, source.width, source.height, Bitmap.Config.ARGB_8888)
    }

    /** Returns null for varied edges, nearly empty art, or a framed scene with only flat margins. */
    internal fun cutoutPixels(pixels: IntArray, width: Int, height: Int): IntArray? {
        if (width < 16 || height < 16 || pixels.size != width * height) return null
        val top = (height * .015f).toInt()
        val bottom = (height * .985f).toInt().coerceAtMost(height - 1)
        val left = (width * .015f).toInt()
        val right = (width * .985f).toInt().coerceAtMost(width - 1)
        val sides = arrayOf(IntArray(width) { pixels[top * width + it] },
            IntArray(width) { pixels[bottom * width + it] },
            IntArray(height) { pixels[it * width + left] }, IntArray(height) { pixels[it * width + right] })
        val histogram = IntArray(4096)
        fun bucket(pixel: Int): Int = ((pixel ushr 20) and 15) * 256 + ((pixel ushr 12) and 15) * 16 + ((pixel ushr 4) and 15)
        sides.forEach { side -> side.forEach { if (it ushr 24 >= 250) histogram[bucket(it)]++ } }
        val dominant = histogram.indices.maxByOrNull { histogram[it] } ?: return null
        if (histogram[dominant] == 0) return null
        val candidates = sides.flatMap { side -> side.filter { bucket(it) == dominant && it ushr 24 >= 250 } }
        fun median(shift: Int): Int = candidates.map { (it ushr shift) and 255 }.sorted()[candidates.size / 2]
        val red = median(16); val green = median(8); val blue = median(0)
        fun distance(pixel: Int): Int = maxOf(abs(((pixel ushr 16) and 255) - red),
            abs(((pixel ushr 8) and 255) - green), abs((pixel and 255) - blue))
        val shares = sides.map { side -> side.count { it ushr 24 >= 250 && distance(it) <= 22 }.toFloat() / side.size }
        if (shares.count { it >= .65f } < 3 || shares.average() < .75) return null
        var removed = 0; var foreground = 0; var centralRemoved = 0; var centralCount = 0
        val result = IntArray(pixels.size)
        for (y in 0 until height) for (x in 0 until width) {
            val index = y * width + x
            val original = pixels[index]
            // Preserve distant colors; soften only the narrow JPEG/antialias transition around the key.
            val matte = ((distance(original) - 12) / 30f).coerceIn(0f, 1f)
            if (matte < .05f) removed++
            if (matte > .95f) foreground++
            if (x in width / 3 until 2 * width / 3 && y in height / 3 until 2 * height / 3) {
                centralCount++
                if (matte < .05f) centralRemoved++
            }
            result[index] = (original and 0x00ffffff) or (((original ushr 24) * matte).toInt() shl 24)
        }
        val removedShare = removed.toFloat() / pixels.size
        if (removedShare !in .15f.. .90f || foreground < pixels.size * .05f || centralRemoved < centralCount * .08f) return null
        return result
    }
}
