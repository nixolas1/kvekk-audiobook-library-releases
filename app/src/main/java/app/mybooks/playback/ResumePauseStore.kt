package app.mybooks.playback

import android.content.Context

/** Same selection with bounded decoder settling; explicit seeks clear this snapshot before resume. */
internal data class SavedPause(val bookId: String, val track: Int, val positionMs: Long, val at: Long) {
    fun target(bookId: String, track: Int, positionMs: Long, now: Long, profile: ResumeRewindProfile): Long? {
        if (this.bookId != bookId || this.track != track || now < at) return null
        // Media3 can settle a few milliseconds after the pause callback. Keep this allowance much
        // smaller than a deliberate seek, which independently invalidates the saved pause.
        if (positionMs < (this.positionMs - POSITION_TOLERANCE_MS).coerceAtLeast(0) ||
            positionMs > this.positionMs + POSITION_TOLERANCE_MS) return null
        val seconds = profile.secondsFor(now - at)
        return if (seconds > 0 && positionMs > 0) (positionMs - seconds * 1000L).coerceAtLeast(0) else null
    }
    companion object { const val POSITION_TOLERANCE_MS = 250L }
}

internal class ResumePauseStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("resume_pause", Context.MODE_PRIVATE)
    fun read(): SavedPause? = prefs.getString("book", null)?.let {
        SavedPause(it, prefs.getInt("track", -1), prefs.getLong("position", 0), prefs.getLong("at", 0))
    }
    fun pause(bookId: String, track: Int, positionMs: Long) {
        val previous = read()
        if (previous?.bookId == bookId && previous.track == track && previous.positionMs == positionMs) return
        prefs.edit().putString("book", bookId).putInt("track", track).putLong("position", positionMs)
            .putLong("at", System.currentTimeMillis()).apply()
    }
    fun clear() { prefs.edit().clear().apply() }
}
