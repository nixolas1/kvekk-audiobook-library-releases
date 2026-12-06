package app.mybooks.data

import app.mybooks.playback.ConfirmedOutputClock
import app.mybooks.playback.BookOutputEvidence
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ListeningActivityTest {
    @Test fun speedSeekPauseAndBufferNeverManufactureDuration() {
        val clock = ConfirmedOutputClock()
        clock.confirm("book")
        assertNull(clock.sampleInterval("book", true, 0, 0, 0, 100_000))
        // Twice-speed position advancement still represents one second of wall time.
        assertEquals(1000L, clock.sampleInterval("book", true, 1000, 0, 2000, 101_000)!!.listenedMs)
        clock.breakInterval() // seek or output transition
        assertNull(clock.sampleInterval("book", true, 2000, 0, 600_000, 102_000))
        assertEquals(1000L, clock.sampleInterval("book", true, 3000, 0, 602_000, 103_000)!!.listenedMs)
        assertNull(clock.sampleInterval("book", false, 4000, 0, 602_000, 104_000))
        assertNull(clock.sampleInterval("book", true, 50_000, 0, 602_000, 150_000))
        assertNull(clock.sampleInterval("remote", true, 51_000, 0, 604_000, 151_000))
        // A new clock after a crash cannot backfill elapsed time.
        assertNull(ConfirmedOutputClock().sampleInterval("book", true, 90_000, 0, 700_000, 190_000))
    }
    @Test fun naturalEndRetainsConfirmedBookAcrossSinkResetButNeverAnotherSelectionOrCast() {
        val clock = ConfirmedOutputClock()
        val evidence = BookOutputEvidence()
        evidence.select("book", newSelection = true)
        assertFalse(evidence.hasConfirmed("book"))
        clock.confirm("book"); evidence.confirm("book")
        evidence.select("book") // Automatic chapter/file transition within the book.
        clock.reset() // Final AudioTrack pause/rearm can precede STATE_ENDED.
        assertFalse(clock.isConfirmed("book"))
        assertTrue(evidence.hasConfirmed("book"))
        evidence.select("other")
        assertFalse(evidence.hasConfirmed("book")); assertFalse(evidence.hasConfirmed("other"))
        evidence.confirm("other"); evidence.select("other", newSelection = true)
        assertFalse(evidence.hasConfirmed("other"))
        evidence.confirm("other"); evidence.clear() // Cast handover or player error.
        assertFalse(evidence.hasConfirmed("other"))
    }
    @Test fun midnightAndDstConserveMeasuredTime() {
        val zone = ZoneId.of("America/New_York")
        val midnight = LocalDate.of(2026, 11, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val parts = splitListeningDays(midnight - 2000, 5000, zone)
        assertEquals(listOf(ListeningDay("2026-10-31", 2000), ListeningDay("2026-11-01", 3000)), parts)
        val dstDay = splitListeningDays(midnight, 25 * 3_600_000L, zone)
        assertEquals(listOf(ListeningDay("2026-11-01", 25 * 3_600_000L)), dstDay)
        assertEquals(25 * 3_600_000L, dstDay.sumOf { it.durationMs })
    }
    @Test fun manualAndBulkReadMarksNeverCountInAnyPeriod() {
        val today = LocalDate.of(2026, 11, 14)
        val state = ListeningActivityState(
            days = listOf(ListeningDay(today.toString(), 90_000)),
            completions = (1..47).map { ListeningCompletion("manual-$it", today.toString(), "manual") },
        )
        ListeningPeriod.entries.forEach { period ->
            assertEquals(period.name, ListeningTotals(90_000, 0), listeningTotals(state, period, today))
        }
    }
    @Test fun playbackCompletionsUseTheirOwnPeriodAndDeduplicateMixedRecords() {
        val today = LocalDate.of(2026, 11, 14)
        val state = ListeningActivityState(completions = listOf(
            ListeningCompletion("weekly", "2026-11-14", "playback"),
            ListeningCompletion("weekly", "2026-11-13", "playback"),
            ListeningCompletion("weekly", "2026-11-14", "manual"),
            ListeningCompletion("monthly", "2026-11-01", "playback"),
            ListeningCompletion("monthly", "2026-11-14", "manual"),
            ListeningCompletion("yearly", "2026-10-01", "playback"),
            ListeningCompletion("yearly", "2026-11-14", "manual"),
            ListeningCompletion("retained", "2025-12-01", "playback"),
            ListeningCompletion("retained", "2026-11-14", "manual"),
            ListeningCompletion("manual-only", "2026-11-14", "manual"),
        ))
        mapOf(ListeningPeriod.WEEK to 1, ListeningPeriod.MONTH to 2,
            ListeningPeriod.YEAR to 3, ListeningPeriod.ALL to 4).forEach { (period, expected) ->
            assertEquals(period.name, expected, listeningTotals(state, period, today).finishedWorks)
        }
    }
    @Test fun periodCompletionsDeduplicateWorksAndNeverBackfillReadFlags() {
        val state = ListeningActivityState(days = listOf(ListeningDay("2026-11-09", 60_000), ListeningDay("2026-11-08", 20_000)),
            completions = listOf(ListeningCompletion("work", "2026-11-09", "manual"), ListeningCompletion("work", "2026-11-09", "playback"), ListeningCompletion("other", "2026-10-01", "manual")))
        assertEquals(ListeningTotals(80_000, 1), listeningTotals(state, ListeningPeriod.WEEK, LocalDate.of(2026, 11, 9)))
        assertEquals(ListeningTotals(80_000, 1), listeningTotals(state, ListeningPeriod.MONTH, LocalDate.of(2026, 11, 9)))
        assertEquals(ListeningTotals(80_000, 1), listeningTotals(state, ListeningPeriod.ALL, LocalDate.of(2026, 11, 9)))
        assertEquals(ListeningTotals(0, 0), listeningTotals(ListeningActivityState(), ListeningPeriod.ALL, LocalDate.of(2026, 11, 9)))
        // Stored calendar buckets are unchanged when viewed after timezone travel.
        assertEquals(20_000L, listeningTotals(state, ListeningPeriod.ALL, LocalDate.of(2026, 11, 8)).durationMs)
    }
    @Test fun rollingWeekIncludesTodayAndSixPriorDaysAcrossYearAndWeekBoundaries() {
        for (today in listOf(LocalDate.of(2027, 1, 3), LocalDate.of(2026, 11, 9), LocalDate.of(2026, 11, 15))) {
            val state = ListeningActivityState(days = (-1L..7L).map { ListeningDay(today.minusDays(it).toString(), 1000) },
                completions = (-1L..7L).map { ListeningCompletion("book-$it", today.minusDays(it).toString(), "playback") })
            assertEquals(today.minusDays(6), listeningPeriodStart(ListeningPeriod.WEEK, today))
            assertEquals(ListeningTotals(7000, 7), listeningTotals(state, ListeningPeriod.WEEK, today))
            val buckets = listeningBuckets(state, ListeningPeriod.WEEK, today)
            assertEquals(7, buckets.size)
            assertEquals(today.minusDays(6), buckets.first().start)
            assertEquals(today, buckets.last().end)
            assertEquals(7000L, buckets.sumOf { it.durationMs })
        }
    }
    @Test fun rollingRangesIncludeTheirFirstDayAndExcludeFutureDaysAcrossLeapAndYearBoundaries() {
        for (today in listOf(LocalDate.of(2027, 1, 3), LocalDate.of(2024, 3, 31))) {
            val starts = mapOf(ListeningPeriod.MONTH to today.minusDays(29),
                ListeningPeriod.SIX_MONTHS to today.minusMonths(6).plusDays(1),
                ListeningPeriod.TWELVE_MONTHS to today.minusMonths(12).plusDays(1))
            starts.forEach { (period, first) ->
                assertEquals(first, listeningPeriodStart(period, today))
                val state = ListeningActivityState(days = listOf(
                    ListeningDay(first.minusDays(1).toString(), 100), ListeningDay(first.toString(), 10),
                    ListeningDay(today.toString(), 20), ListeningDay(today.plusDays(1).toString(), 200)),
                    completions = listOf(ListeningCompletion("first", first.toString(), "playback"),
                        ListeningCompletion("old", first.minusDays(1).toString(), "playback"),
                        ListeningCompletion("future", today.plusDays(1).toString(), "playback")))
                assertEquals(ListeningTotals(30, 1), listeningTotals(state, period, today))
                val buckets = listeningBuckets(state, period, today)
                assertEquals(first, buckets.first().start)
                assertEquals(today, buckets.last().end)
                assertEquals(30L, buckets.sumOf { it.durationMs })
                buckets.zipWithNext().forEach { (a, b) -> assertEquals(a.end.plusDays(1), b.start) }
            }
            assertEquals(today.withDayOfYear(1), listeningPeriodStart(ListeningPeriod.YEAR, today))
        }
    }
    @Test fun chartsCoverSelectedPeriodOnceAndExcludeFutureCalendarDays() {
        val today = LocalDate.of(2026, 11, 17)
        val state = ListeningActivityState(trackingStartedDay = "2025-11-18", days = (0L..365L).map {
            ListeningDay(today.minusDays(it).toString(), 1000)
        } + ListeningDay("2026-11-18", 50_000))
        ListeningPeriod.entries.forEach { period ->
            val buckets = listeningBuckets(state, period, today)
            assertEquals(today, buckets.last().end)
            buckets.zipWithNext().forEach { (a, b) -> assertEquals(a.end.plusDays(1), b.start) }
            val expected = if (period == ListeningPeriod.ALL) 365_000L else listeningTotals(state, period, today).durationMs
            assertEquals(period.name, expected, buckets.sumOf { it.durationMs })
        }
        assertEquals(listOf(7L, 7L, 7L, 7L, 2L), listeningBuckets(state, ListeningPeriod.MONTH, today).map { java.time.temporal.ChronoUnit.DAYS.between(it.start, it.end) + 1 })
        assertEquals(LocalDate.of(2026, 1, 1), listeningBuckets(state, ListeningPeriod.YEAR, today).first().start)
    }
    @Test fun recordedDatesStayStableAfterTravelAndMidnightSplitUsesRecordingZone() {
        val instant = java.time.Instant.parse("2026-01-01T00:30:00Z").toEpochMilli()
        val west = splitListeningDays(instant, 1000, ZoneId.of("America/Los_Angeles"))
        val east = splitListeningDays(instant, 1000, ZoneId.of("Asia/Tokyo"))
        assertEquals("2025-12-31", west.single().date)
        assertEquals("2026-01-01", east.single().date)
        val state = ListeningActivityState(days = west + east)
        assertEquals(1000L, listeningTotals(state, ListeningPeriod.YEAR, LocalDate.of(2026, 1, 1)).durationMs)
        assertEquals(2000L, listeningBuckets(state, ListeningPeriod.WEEK, LocalDate.of(2026, 1, 1)).sumOf { it.durationMs })
    }

}
