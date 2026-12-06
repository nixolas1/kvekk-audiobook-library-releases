package app.mybooks.playback

import android.content.SharedPreferences

/** Device-local, per-book presentation settings, deliberately separate from audio metadata. */
internal class ChapterNumberingStore(private val prefs: SharedPreferences) {
    fun read(bookId: String): ChapterNumbering = ChapterNumbering(
        prefs.getInt("$bookId.intros", 0).coerceAtLeast(0))
    fun write(bookId: String, value: ChapterNumbering) {
        prefs.edit().putInt("$bookId.intros", value.introCount.coerceAtLeast(0)).apply()
    }
}
