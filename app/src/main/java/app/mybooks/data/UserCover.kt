package app.mybooks.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import android.net.Uri
import java.io.File
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Unique private files also give image loaders a fresh cache key on every replacement. */
fun isUserCover(url: String?): Boolean = url?.startsWith("file:") == true &&
    url.substringAfterLast('/').startsWith("user-cover-")

class UserCoverStore(private val context: Context, private val dao: LibraryDao) {
    /** The app image loader also resolves private Audiobookshelf artwork with its native client. */
    internal suspend fun replaceFromCatalog(bookId: String, image: String) {
        val request = ImageRequest.Builder(context).data(image).size(2048).allowHardware(false).build()
        val result = context.imageLoader.execute(request) as? SuccessResult ?: error("Image unavailable")
        val bitmap = (result.drawable as? BitmapDrawable)?.bitmap ?: error("Unreadable cover image")
        require(bitmap.width > 1 && bitmap.height > 1)
        writeCover(bookId) { file ->
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
    }

    suspend fun replace(bookId: String, uri: Uri) = writeCover(bookId) { file ->
        context.contentResolver.openInputStream(uri)?.use { input ->
            file.outputStream().use { output ->
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= 20 * 1024 * 1024) { "Choose an image smaller than 20 MB." }
                    output.write(buffer, 0, count)
                }
            }
        } ?: error("Cannot open this image.")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 100_000_000) { "Choose a valid image." }
        val pixels = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (bounds.outWidth / inSampleSize > 2048 || bounds.outHeight / inSampleSize > 2048) inSampleSize *= 2
        }
        val decoded = BitmapFactory.decodeFile(file.path, pixels)
            ?: error("Choose a readable image.")
        decoded.recycle()
    }

    private suspend fun writeCover(bookId: String, write: (File) -> Unit) = withContext(Dispatchers.IO) {
        val directory = File(context.filesDir, "covers").apply { mkdirs() }
        val file = File(directory, "user-cover-${UUID.randomUUID()}.image")
        var attached = false
        try {
            write(file)
            coroutineContext.ensureActive()
            // A committed update must retain its file even if the saving caller is cancelled.
            withContext(NonCancellable) {
                attached = dao.updateCover(bookId, Uri.fromFile(file).toString()) == 1
                check(attached) { "This book is no longer in your library." }
            }
        } catch (failure: Throwable) {
            if (!attached) file.delete()
            throw failure
        }
        // Older images are deliberately retained: another in-flight reader may still use them.
    }
}
