package app.mybooks.playback

import android.os.Bundle
import androidx.media3.session.SessionCommand

internal enum class HistorySeekAction(val journalName: String) {
    SEEK("Seek"),
    SKIP_BACK("Skip back"), SKIP_FORWARD("Skip forward"),
    CHAPTER_SELECTED("Chapter selected"), HISTORY_RESTORED("Restored from history");

    val relative get() = this == SKIP_BACK || this == SKIP_FORWARD
}

/** One command carries both intent and destination; there is no separate asynchronous label setter. */
internal data class HistorySeekRequest(
    val bookId: String, val action: HistorySeekAction, val trackIndex: Int = -1,
    val positionMs: Long = 0, val deltaMs: Long = 0,
) {
    fun resolve(currentBookId: String?, playlistBookIds: List<String>, current: HistoryPosition,
        durationMs: (Int) -> Long): HistoryPosition? {
        if (bookId.isBlank() || currentBookId != bookId || current.trackIndex !in playlistBookIds.indices) return null
        var targetTrack = if (action.relative) current.trackIndex else trackIndex
        if (targetTrack !in playlistBookIds.indices || playlistBookIds[targetTrack] != bookId) return null
        val position = if (action.relative) {
            if ((action == HistorySeekAction.SKIP_BACK && deltaMs >= 0) ||
                (action == HistorySeekAction.SKIP_FORWARD && deltaMs <= 0)) return null
            // Clamp overflow as well as ordinary seeks beyond the beginning/end of a file.
            if (deltaMs > 0 && current.positionMs > Long.MAX_VALUE - deltaMs) Long.MAX_VALUE
            else (current.positionMs + deltaMs).coerceAtLeast(0)
        } else positionMs.takeIf { it >= 0 } ?: return null
        var targetPosition = position
        if (action == HistorySeekAction.SKIP_BACK) {
            // Carry the unconsumed interval across files, without ever leaving this book.
            // Unknown previous durations cannot supply a truthful offset, so stop at the known start.
            var remaining = if (deltaMs == Long.MIN_VALUE) Long.MAX_VALUE else -deltaMs
            targetPosition = current.positionMs.coerceAtLeast(0)
            while (remaining > targetPosition && targetTrack > 0 && playlistBookIds[targetTrack - 1] == bookId) {
                val previousDuration = durationMs(targetTrack - 1)
                if (previousDuration <= 0) break
                remaining -= targetPosition
                targetTrack--
                targetPosition = previousDuration
            }
            targetPosition = (targetPosition - remaining).coerceAtLeast(0)
        }
        val duration = durationMs(targetTrack)
        return HistoryPosition(targetTrack, if (duration > 0) targetPosition.coerceAtMost(duration) else targetPosition)
    }

    fun toBundle() = Bundle().apply {
        putString("book", bookId); putString("action", action.name)
        putInt("track", trackIndex); putLong("position", positionMs); putLong("delta", deltaMs)
    }
}

internal object HistorySeekCommands {
    const val NAME = "app.mybooks.playback.HISTORY_SEEK"
    val command get() = SessionCommand(NAME, Bundle.EMPTY)
    fun decode(args: Bundle): HistorySeekRequest? = runCatching {
        val bookId = args.getString("book")?.takeIf { it.isNotBlank() } ?: return null
        val action = HistorySeekAction.entries.firstOrNull { it.name == args.getString("action") } ?: return null
        if (action.relative && !args.containsKey("delta")) return null
        if (!action.relative && (!args.containsKey("track") || !args.containsKey("position"))) return null
        HistorySeekRequest(bookId, action, args.getInt("track", -1), args.getLong("position", -1), args.getLong("delta"))
    }.getOrNull()
}

/** Media3 masks a seek at the exact end to the final microsecond, which rounds down by one ms. */
internal data class PendingHistorySeek(val request: HistorySeekRequest, val target: HistoryPosition) {
    fun matches(oldBookId: String?, newBookId: String?, trackIndex: Int, positionMs: Long): Boolean =
        oldBookId == request.bookId && newBookId == request.bookId && target.trackIndex == trackIndex &&
            positionMs <= target.positionMs && target.positionMs - positionMs in 0..1
}
