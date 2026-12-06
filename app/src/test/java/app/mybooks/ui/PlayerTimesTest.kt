package app.mybooks.ui

import app.mybooks.data.ListeningSettings
import app.mybooks.data.PlayerTime
import org.junit.Assert.*
import org.junit.Test

class PlayerTimesTest {
    @Test fun defaultsShowChapterElapsedBookRemainingAndChapterDuration() {
        val settings = ListeningSettings()
        val book = BookClock(30 * 60_000L, 120 * 60_000L)
        val labels = listOf(settings.leftTime, settings.middleTime, settings.rightTime).map {
            playerTimeText(it, 38_000, 18 * 60_000L, book, 1f, false)
        }
        assertEquals(listOf("0:38", "1 h 30 min left", "18:00"), labels)
    }
    @Test fun speedOnlyAdjustsRemainingTimesWhenChosen() {
        val book = BookClock(60_000, 241_000)
        assertEquals("−1:30", playerTimeText(PlayerTime.CHAPTER_REMAINING, 60_000, 240_000, book, 2f, true))
        assertEquals("4:00", playerTimeText(PlayerTime.CHAPTER_DURATION, 60_000, 240_000, book, 2f, true))
        assertEquals("−3:00", playerTimeText(PlayerTime.CHAPTER_REMAINING, 60_000, 240_000, book, 2f, false))
    }
    @Test fun wholeBookRemainingUsesLiveFileLengthAndSpeedPreference() {
        val lengths = fileLengths(emptyList(), listOf(120_000, 0, 300_000), 1, 180_000)
        val progress = bookClock(lengths, 1, 60_000)
        assertEquals("7 min left", playerTimeText(PlayerTime.BOOK_REMAINING, 0, null, progress, 2f, false))
        assertEquals("4 min left", playerTimeText(PlayerTime.BOOK_REMAINING, 0, null, progress, 2f, true))
        val unknown = bookClock(fileLengths(emptyList(), listOf(120_000, 180_000, 0), 1, 180_000), 1, 60_000)
        assertEquals("--:--", playerTimeText(PlayerTime.BOOK_REMAINING, 0, null, unknown, 1f, false))
    }
    @Test fun unknownBookDurationStaysUnknownAndHiddenIsEmpty() {
        assertEquals("--:--", playerTimeText(PlayerTime.BOOK_REMAINING, 0, null, BookClock(0, null), 1f, false))
        assertEquals("", playerTimeText(PlayerTime.HIDDEN, 0, null, BookClock(null, null), 1f, false))
        assertEquals("−0:00", playerTimeText(PlayerTime.CHAPTER_REMAINING, 2000, 1000, BookClock(null, null), 0f, true))
    }
}
