package app.mybooks.playback

import android.os.Bundle
import androidx.media3.session.SessionCommand

/** App-UID-only contract between the driving facade and the canonical playback service. */
internal object DrivingBridgeCommands {
    const val BRIDGE_HINT = "app.mybooks.driving.BRIDGE"
    const val STATE = "app.mybooks.driving.STATE"
    const val SEEK = "app.mybooks.driving.SEEK"
    val state get() = SessionCommand(STATE, Bundle.EMPTY)
    val seek get() = SessionCommand(SEEK, Bundle.EMPTY)
    const val BOOK_ID = "bookId"
    const val CHAPTER_INDEX = "chapterIndex"
    const val POSITION_MS = "positionMs"
    const val DURATION_MS = "durationMs"
    const val BOOK_PERCENT = "bookPercent"
    const val CHAPTER_TITLES = "chapterTitles"
    const val CHAPTER_TRACKS = "chapterTracks"
    const val CHAPTER_STARTS = "chapterStarts"
}
