package app.mybooks.ui

import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import org.junit.Assert.*
import org.junit.Test

class FormatTest {
    @Test fun clockShowsHoursOnlyWhenNeeded() {
        assertEquals("0:00", clock(-5))
        assertEquals("4:05", clock(245_999))
        assertEquals("1:04:05", clock(3_845_000))
    }

    @Test fun lengthAndSizeAreOmittedWhenUnknown() {
        assertNull(formatLength(0)); assertNull(formatBytes(0)); assertNull(formatBytes(-1))
        assertEquals("Under 1 min", formatLength(20_000))
        assertEquals("45 min", formatLength(45 * 60_000L))
        assertEquals("11 h", formatLength(11 * 3_600_000L))
        assertEquals("11 h 30 min", formatLength(11 * 3_600_000L + 30 * 60_000L))
        assertEquals("412 MB", formatBytes(412L * 1024 * 1024))
        assertEquals("1.4 GB", formatBytes((1.4 * 1024 * 1024 * 1024).toLong()))
    }

    @Test fun releaseDatesFollowTheDetailTheSourceGave() {
        assertEquals("May 4, 2019", formatReleaseDate("2019-05-04"))
        assertEquals("May 4, 2019", formatReleaseDate("2019-05-04T10:00:00Z"))
        assertEquals("May 2019", formatReleaseDate("2019-05"))
        assertEquals("2019", formatReleaseDate("2019"))
        assertEquals("2019", releaseYear("2019-05-04"))
    }

    @Test fun notableReleaseFlagsUpcomingAndRecentOnly() {
        val today = java.time.LocalDate.of(2026, 10, 20)
        assertEquals("Releases May 4, 2027", notableRelease("2027-05-04", today))
        assertEquals("Releases Oct 21, 2026", notableRelease("2026-10-21T00:00:00Z", today))
        assertEquals("Releases 2027", notableRelease("2027", today))
        assertNull(notableRelease("2026", today))
        assertEquals("Releases Nov 2026", notableRelease("2026-11", today))
        assertEquals("Released Oct", notableRelease("2026-10", today))
        assertEquals("Released Sep", notableRelease("2026-09", today))
        assertEquals("Released Aug", notableRelease("2026-08", today))
        assertEquals("Released Oct 12", notableRelease("2026-10-12", today))
        assertEquals("Released Oct 20", notableRelease("2026-10-20", today))
        assertEquals("Released Sep 20", notableRelease("2026-09-20", today))
        assertEquals("Released Sep 19", notableRelease("2026-09-19", today))
        assertEquals("Released Aug 20", notableRelease("2026-08-20", today))
        assertNull(notableRelease("2026-08-19", today))
        assertEquals("Released Dec 28, 2026", notableRelease("2026-12-28", java.time.LocalDate.of(2027, 1, 5)))
        listOf(null, "", "soon", "2027-13-01", "2027-02-30").forEach { assertNull(it, notableRelease(it, today)) }
    }

    @Test fun releaseLabelsDistinguishFutureAndReleaseDay() {
        val today = java.time.LocalDate.of(2026, 11, 9)
        assertEquals("Releases", releaseDateLabel("2026-11-10", today))
        assertEquals("Released", releaseDateLabel("2026-11-09", today))
        assertEquals("Released", releaseDateLabel("2020-01-01", today))
        assertEquals("Releases", releaseDateLabel("2027", today))
        assertFalse(releaseIsFuture("2026-11", today))
        assertTrue(releaseIsFuture("2026-12", today))
        assertFalse(releaseIsFuture(null, today))
        assertEquals("Released Dec 31, 2026", notableRelease("2026-12-31", java.time.LocalDate.of(2027, 2, 28)))
        assertNull(notableRelease("2026-12-27", java.time.LocalDate.of(2027, 2, 28)))
    }

    @Test fun releaseCountdownUsesDayWeekAndRoundedMonthBoundaries() {
        val today = java.time.LocalDate.of(2026, 11, 10)
        listOf(1L to "tomorrow", 2L to "in 2 days", 13L to "in 13 days", 14L to "in 2 weeks",
            20L to "in 2 weeks", 21L to "in 3 weeks", 28L to "in 4 weeks", 60L to "in 8 weeks",
            61L to "in 2 months", 74L to "in 2 months", 75L to "in 3 months").forEach { (days, expected) ->
            assertEquals("$days days", expected, releaseCountdown(today.plusDays(days).toString(), today))
        }
        assertEquals("tomorrow", releaseCountdown("2026-11-11T00:00:00Z", today))
        assertEquals("tomorrow", releaseCountdown("2027-01-01", java.time.LocalDate.of(2026, 12, 31)))
        assertEquals("in 2 days", releaseCountdown("2028-03-01", java.time.LocalDate.of(2028, 2, 28)))
    }

    @Test fun releaseCountdownOmitsPastTodayInvalidAndPartialDates() {
        val today = java.time.LocalDate.of(2026, 11, 10)
        listOf(null, "", "soon", "2027-13-01", "2027-02-30", "0001-01-01", "2026-11-09", "2026-11-10",
            "2027", "2026-12").forEach { assertNull(it, releaseCountdown(it, today)) }
    }

    @Test fun invalidReleaseDatesAreNeverInvented() {
        listOf(null, "", "soon", "2019-13-01", "2019-02-30", "0001-01-01", "05/04/2019").forEach {
            assertNull(it, formatReleaseDate(it)); assertNull(it, releaseYear(it))
        }
    }

    @Test fun metaLineSkipsMissingParts() {
        assertEquals("", joinMeta(null, "", " "))
        assertEquals("11 h  ·  2019", joinMeta("11 h", null, "2019"))
    }

    @Test fun bookLengthFallsBackToFilesOnlyWhenEveryFileIsKnown() {
        assertEquals(500L, lengthOf(Book(title = "a", durationMs = 500, tracks = listOf(AudioTrack("u", "n", 100)))))
        assertEquals(300L, lengthOf(Book(title = "a", tracks = listOf(AudioTrack("u1", "n1", 100), AudioTrack("u2", "n2", 200)))))
        assertEquals(0L, lengthOf(Book(title = "a", tracks = listOf(AudioTrack("u1", "n1", 100), AudioTrack("u2", "n2", 0)))))
        assertEquals(0L, lengthOf(Book(title = "a")))
        assertEquals(0L, sizeOf(Book(title = "a", tracks = listOf(AudioTrack("u", "n", 1, sizeBytes = 0)))))
        assertEquals(30L, sizeOf(Book(title = "a", tracks = listOf(AudioTrack("u1", "n1", sizeBytes = 10), AudioTrack("u2", "n2", sizeBytes = 20)))))
    }

    @Test fun singleFileProgressUsesPlayerDuration() {
        val p = listenProgress(listOf(0L), listOf("book.m4b"), "", 90_000, 600_000)
        assertEquals(0, p.fileIndex); assertEquals(90_000L, p.bookElapsedMs); assertEquals(600_000L, p.bookTotalMs)
    }

    @Test fun multiFileProgressAddsEarlierFiles() {
        val p = listenProgress(listOf(100L, 200L, 300L), listOf("a", "b", "c"), "b", 50, 200)
        assertEquals(1, p.fileIndex); assertEquals(150L, p.bookElapsedMs); assertEquals(600L, p.bookTotalMs)
    }

    @Test fun progressIsFileOnlyWhenTheFileOrLengthsAreUncertain() {
        val unknownLength = listenProgress(listOf(100L, 0L, 300L), listOf("a", "b", "c"), "a", 10, 100)
        assertEquals(0, unknownLength.fileIndex); assertNull(unknownLength.bookElapsedMs); assertEquals(10L, unknownLength.fileElapsedMs)
        val ambiguous = listenProgress(listOf(100L, 100L), listOf("same", "same"), "same", 10, 100)
        assertNull(ambiguous.fileIndex); assertNull(ambiguous.bookTotalMs)
        val unmatched = listenProgress(listOf(100L, 100L), listOf("a", "b"), "other", 10, 100)
        assertNull(unmatched.fileIndex)
    }

    @Test fun positionNeverExceedsFileLength() {
        assertEquals(100L, listenProgress(listOf(100L), listOf("a"), "a", 500, 100).fileElapsedMs)
    }

    @Test fun playerIndexIdentifiesFilesWithDuplicateNames() {
        val progress = listenProgress(listOf(100L, 200L), listOf("same", "same"), "same", 20, 200, currentIndex = 1)
        assertEquals(1, progress.fileIndex)
        assertEquals(120L, progress.bookElapsedMs)
        assertEquals(300L, progress.bookTotalMs)
    }

    @Test fun remainingTimeScalesWithSpeed() {
        assertEquals(40_000L, remainingAtSpeed(60_000, 1.5f))
        assertEquals(0L, remainingAtSpeed(-1, 1f))
        assertEquals("1.25×", speedLabel(1.25f)); assertEquals("1.5×", speedLabel(1.5f)); assertEquals("2×", speedLabel(2f)); assertEquals("0.75×", speedLabel(.75f))
    }
}
