package app.mybooks.ui

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** Private player decoration. Never changes the book's recording artwork or imported original. */
internal class PlayerCoverCutouts(context: Context) {
    private val directory = File(context.filesDir, "player-cover-cutouts")
    private val preferences = context.getSharedPreferences("player-cover-cutouts", Context.MODE_PRIVATE)
    private fun key(bookId: String, source: String): String = MessageDigest.getInstance("SHA-256")
        .digest("$bookId\u0000$source".toByteArray()).joinToString("") { "%02x".format(it) }
    fun find(bookId: String, source: String?): String? = source?.let {
        val key = key(bookId, it)
        val name = preferences.getString(key, null) ?: "$key.png"
        File(directory, name).takeIf(File::isFile)?.absolutePath
    }
    suspend fun apply(bookId: String, source: String, bitmap: Bitmap): String = withContext(Dispatchers.IO) {
        check(directory.isDirectory || directory.mkdirs()) { "Could not save player artwork" }
        val key = key(bookId, source)
        val previous = find(bookId, source)
        // Every successful apply has a fresh image-loader identity, including repeated edits.
        val destination = File(directory, "$key-${java.util.UUID.randomUUID()}.png")
        try {
            destination.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            ensureActive()
            check(preferences.edit().putString(key, destination.name).commit()) { "Could not save player artwork" }
        } catch (failure: Throwable) { destination.delete(); throw failure }
        previous?.let { File(it).delete() }
        destination.absolutePath
    }
    suspend fun restore(bookId: String, source: String) = withContext(Dispatchers.IO) {
        val active = find(bookId, source)?.let(::File)
        check(active == null || !active.exists() || active.delete()) { "Could not restore original cover" }
        check(preferences.edit().remove(key(bookId, source)).commit()) { "Could not restore original cover" }
    }
}
