package app.mybooks.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import app.mybooks.AudiobookApp
import app.mybooks.BuildConfig
import app.mybooks.R
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Precision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.net.URI
import java.security.MessageDigest
import java.util.Base64

/** Read grants expose only sized cover images for real library IDs, never source URLs or files. */
class DrivingArtworkProvider : ContentProvider() {
    override fun onCreate(): Boolean = true
    override fun getType(uri: Uri): String? = if (drivingArtworkId(uri.toString(), AUTHORITY) != null) "image/png" else null

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read-only artwork")
        val bookId = drivingArtworkId(uri.toString(), AUTHORITY) ?: throw FileNotFoundException("Unknown artwork")
        return openPipeHelper(uri, "image/png", null, bookId) { output, _, _, _, _ ->
            ParcelFileDescriptor.AutoCloseOutputStream(output).use { stream ->
                runBlocking(Dispatchers.IO) {
                    val bytes = try {
                        withTimeoutOrNull(10_000) { work.withPermit { cover(bookId) } } ?: fallback()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        fallback()
                    }
                    runCatching { stream.write(bytes) }
                }
            }
        }
    }

    private suspend fun cover(bookId: String): ByteArray {
        val ctx = requireNotNull(context)
        val book = (ctx.applicationContext as AudiobookApp).library.dao.book(bookId) ?: return fallback()
        val source = book.coverUrl?.takeIf(String::isNotBlank) ?: return fallback()
        // Identity includes the saved cover model so changing cover art invalidates this derivative.
        val key = MessageDigest.getInstance("SHA-256").digest("$bookId\n$source".toByteArray())
            .joinToString("") { "%02x".format(it) }
        val directory = File(ctx.cacheDir, "driving-art").apply { mkdirs() }
        val cached = File(directory, "$key.png")
        if (cached.isFile) {
            cached.setLastModified(System.currentTimeMillis())
            // A parallel request may trim this derivative after the existence check.
            runCatching { cached.readBytes() }.getOrNull()?.let { return it }
        }
        val drawable = try {
            // Use the app's authenticated source fetchers and normal memory/disk image cache.
            ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(source).size(512)
                .precision(Precision.EXACT).allowHardware(false).build()).drawable
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return fallback()
        val width = drawable.intrinsicWidth.coerceAtLeast(1)
        val height = drawable.intrinsicHeight.coerceAtLeast(1)
        val factor = 512.0 / maxOf(width, height)
        val bitmap = drawable.toBitmap((width * factor).toInt().coerceAtLeast(1), (height * factor).toInt().coerceAtLeast(1))
        val bytes = ByteArrayOutputStream().use { out ->
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
        runCatching {
            synchronized(cacheLock) {
                val temporary = File.createTempFile("art-", ".tmp", directory)
                try { temporary.writeBytes(bytes); temporary.renameTo(cached) } finally { temporary.delete() }
                // Small derived cache; Coil remains responsible for source image caching.
                directory.listFiles()?.filter { it.extension == "png" }?.sortedByDescending(File::lastModified)
                    ?.drop(64)?.forEach(File::delete)
            }
        }
        return bytes
    }

    private fun fallback(): ByteArray = ByteArrayOutputStream().use { out ->
        ContextCompat.getDrawable(requireNotNull(context), R.drawable.ic_driving_library)!!
            .toBitmap(256, 256).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        out.toByteArray()
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()

    companion object {
        private const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.driving-art"
        private val work = Semaphore(2)
        private val cacheLock = Any()
        fun rootUri(): Uri = Uri.parse("content://$AUTHORITY/books")
        fun contentUri(bookId: String): Uri = Uri.parse(drivingArtworkUri(bookId, AUTHORITY))
    }
}

internal fun drivingArtworkUri(bookId: String, authority: String): String =
    "content://$authority/books/" + Base64.getUrlEncoder().withoutPadding().encodeToString(bookId.toByteArray(Charsets.UTF_8))

internal fun drivingArtworkId(value: String, authority: String): String? = runCatching {
    val uri = URI(value)
    if (uri.scheme != "content" || uri.rawAuthority != authority || uri.rawQuery != null || uri.rawFragment != null) return null
    val token = Regex("/books/([A-Za-z0-9_-]{1,1024})").matchEntire(uri.rawPath)?.groupValues?.get(1) ?: return null
    val id = String(Base64.getUrlDecoder().decode(token), Charsets.UTF_8)
    id.takeIf { it.isNotBlank() && drivingArtworkUri(it, authority) == value }
}.getOrNull()
