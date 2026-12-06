package app.mybooks.playback

import androidx.media3.common.Player

/** Local command intent bridges controller connection/item resolution to real Media3 events. */
internal class PlaybackStartTracker {
    data class Request(val bookId: String, val generation: Long)
    private var generation = 0L
    var selected: Request? = null
        private set
    var pending: Request? = null
        private set
    private var prepared = false

    fun start(bookId: String): Request = Request(bookId, ++generation).also {
        selected = it; pending = it; prepared = false
    }
    fun cancel() { pending = null; prepared = false }
    fun clear() { cancel(); selected = null }
    fun fail(bookId: String?, requestGeneration: Long?): Boolean {
        if (bookId != null && selected?.bookId != bookId) return false
        if (requestGeneration != null && selected?.generation != requestGeneration) return false
        cancel()
        return true
    }
    fun paused(bookId: String?) { if (pending?.bookId == bookId) clear() }

    fun loading(bookId: String?, playing: Boolean, playWhenReady: Boolean, playbackState: Int, failed: Boolean): Boolean {
        val request = pending
        if (request != null && request.bookId != bookId) return true
        if (playing || failed || playbackState == Player.STATE_ENDED || (prepared && playbackState == Player.STATE_IDLE)) cancel()
        if (playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_READY) prepared = true
        return !failed && !playing && (pending != null || (playWhenReady && playbackState == Player.STATE_BUFFERING))
    }
}

/** A stale sink-readiness sample cannot make a terminal player look like it is starting. */
internal fun playbackLoading(outputPending: Boolean, startLoading: Boolean, playbackState: Int, failed: Boolean): Boolean =
    !failed && playbackState != Player.STATE_ENDED && (outputPending || startLoading)
