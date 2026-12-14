package app.mybooks.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import app.mybooks.companion.EpubBook
import app.mybooks.companion.EpubIllustration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipFile

internal class CompanionZipArchive(file: File) : Closeable {
    private val lock = Any()
    private val zip = ZipFile(file)
    private var closed = false
    private val caseInsensitiveNames: Map<String, String> = buildMap {
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (!entry.isDirectory) putIfAbsent(entry.name.lowercase(Locale.ROOT), entry.name)
        }
    }

    fun resolveEntryName(rawPath: String): String? = synchronized(lock) {
        if (closed) return null
        val path = rawPath.trimStart('/')
        if (path.isEmpty()) return null
        val exact = zip.getEntry(path)?.takeIf { !it.isDirectory }
        if (exact != null) return exact.name
        val mapped = caseInsensitiveNames[path.lowercase(Locale.ROOT)] ?: return null
        zip.getEntry(mapped)?.takeIf { !it.isDirectory }?.name
    }

    fun openStream(rawPath: String): InputStream? = synchronized(lock) {
        if (closed) return null
        val name = resolveEntryName(rawPath) ?: return null
        val entry = zip.getEntry(name) ?: return null
        runCatching { zip.getInputStream(entry) }.getOrNull()
    }

    fun readUtf8(rawPath: String, maxBytes: Int = 5 * 1024 * 1024): String? {
        val stream = openStream(rawPath) ?: return null
        return stream.use { input ->
            val output = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
            val buffer = ByteArray(8 * 1024)
            while (output.size() <= maxBytes) {
                val read = input.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
            }
            if (output.size() > maxBytes) null else output.toByteArray().toString(Charsets.UTF_8)
        }
    }

    override fun close() = synchronized(lock) {
        if (!closed) {
            closed = true
            runCatching { zip.close() }
        }
    }
}

internal fun isSvgIllustration(epub: EpubBook, illustration: EpubIllustration): Boolean =
    illustration.href.endsWith(".svg", ignoreCase = true) ||
        epub.mediaTypes[illustration.href].equals("image/svg+xml", ignoreCase = true)

/** Keeps a decoded ARGB_8888 bitmap well under the platform's ~100 MB draw limit. */
internal const val MAX_DECODE_PIXELS: Long = 8L * 1024 * 1024

internal fun fitsDecodeBudget(width: Int, height: Int): Boolean = width.toLong() * height <= MAX_DECODE_PIXELS

internal fun chooseSampleSize(width: Int, height: Int, targetLongSide: Int): Int {
    val longSide = maxOf(width, height)
    var sample = 1
    while (longSide > 0 && targetLongSide > 0 && longSide / (sample * 2) >= targetLongSide) {
        sample *= 2
    }
    while (sample < (1 shl 29) && !fitsDecodeBudget(width / sample, height / sample)) {
        sample *= 2
    }
    return sample
}

internal class CompanionImageLoader(
    private val archive: CompanionZipArchive,
    private val opfDir: String,
) {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }

    fun cachedThumbnail(illustration: EpubIllustration): Bitmap? = cache.get("thumb:${illustration.href}")

    fun cachedFull(illustration: EpubIllustration, targetLongSide: Int): Bitmap? {
        val capped = targetLongSide.coerceIn(512, 2048)
        return cache.get("full:$capped:${illustration.href}")
    }

    suspend fun loadThumbnail(illustration: EpubIllustration): Bitmap? =
        decode(illustration, 256, "thumb:${illustration.href}")

    suspend fun loadFull(illustration: EpubIllustration, targetLongSide: Int): Bitmap? {
        val capped = targetLongSide.coerceIn(512, 2048)
        return decode(illustration, capped, "full:$capped:${illustration.href}")
    }

    private suspend fun decode(illustration: EpubIllustration, targetLongSide: Int, key: String): Bitmap? {
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            cache.get(key)?.let { return@withContext it }
            val entryPath = opfDir + illustration.href
            // The stored size comes from the EPUB header parser; only the platform
            // decoder knows the size of the bitmap it will actually allocate.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            archive.openStream(entryPath)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val width = bounds.outWidth
            val height = bounds.outHeight
            if (width <= 0 || height <= 0) return@withContext null
            val options = BitmapFactory.Options().apply {
                inSampleSize = chooseSampleSize(width, height, targetLongSide)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = archive.openStream(entryPath)?.use { stream ->
                runCatching { BitmapFactory.decodeStream(stream, null, options) }.getOrNull()
            }?.let { applyExifRotation(it, entryPath) } ?: return@withContext null
            if (!fitsDecodeBudget(bitmap.width, bitmap.height)) {
                bitmap.recycle()
                return@withContext null
            }
            cache.put(key, bitmap)
            bitmap
        }
    }

    /** Books store rotated scans with EXIF only; WebView honours it, so bitmaps must too. */
    private fun applyExifRotation(bitmap: Bitmap, entryPath: String): Bitmap {
        val orientation = archive.openStream(entryPath)?.use { stream ->
            runCatching { ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
                .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
        if (degrees == 0) return bitmap
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        val rotated = runCatching { Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true) }.getOrDefault(bitmap)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }
}

@Composable
internal fun rememberCompanionThumbnail(
    loader: CompanionImageLoader?,
    epub: EpubBook,
    illustration: EpubIllustration,
): State<Bitmap?> {
    if (loader == null || isSvgIllustration(epub, illustration)) {
        return remember(illustration.href) { mutableStateOf(null) }
    }
    return produceState(initialValue = loader.cachedThumbnail(illustration), key1 = loader, key2 = illustration.href) {
        if (value == null) value = loader.loadThumbnail(illustration)
    }
}

@Composable
internal fun rememberCompanionFullBitmap(
    loader: CompanionImageLoader?,
    epub: EpubBook,
    illustration: EpubIllustration,
    targetLongSide: Int,
): State<Bitmap?> {
    if (loader == null || isSvgIllustration(epub, illustration)) {
        return remember(illustration.href) { mutableStateOf(null) }
    }
    val capped = targetLongSide.coerceIn(512, 2048)
    return produceState(
        initialValue = loader.cachedFull(illustration, capped),
        key1 = loader,
        key2 = "${illustration.href}:$capped",
    ) {
        if (value == null) value = loader.loadFull(illustration, capped)
    }
}
