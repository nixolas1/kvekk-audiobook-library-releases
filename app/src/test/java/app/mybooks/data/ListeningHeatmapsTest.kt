package app.mybooks.data

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class ListeningHeatmapsTest {
    private val utc = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 12, 12)
    private fun instant(text: String) = ZonedDateTime.parse(text).toInstant().toEpochMilli()

    @Test fun calendarIncludesEveryDateOnceIncludingLeapDayAndPartialWeeks() {
        for (year in listOf(2024, 2025, 2026, 2028)) {
            val days = listeningCalendarWeeks(year).flatten().filterNotNull()
            assertEquals(LocalDate.of(year, 1, 1).lengthOfYear(), days.size)
            assertEquals(days.size, days.distinct().size)
            assertEquals(LocalDate.of(year, 1, 1), days.first())
            assertEquals(LocalDate.of(year, 12, 31), days.last())
        }
    }

    @Test fun calendarUsesRecordedDatesSumsDuplicatesAndExcludesFuture() {
        val state = ListeningActivityState(days = listOf(ListeningDay("2026-12-11", 1000), ListeningDay("2026-12-11", 2300),
            ListeningDay("2026-12-13", 7000), ListeningDay("2025-12-31", 500), ListeningDay("invalid", 200)))
        assertEquals(mapOf(today.minusDays(1) to 3300L), listeningCalendarDays(state, 2026, today))
        assertEquals(listOf(2025, 2026), listeningCalendarYears(state, today))
    }

    @Test fun measuredIntervalSplitsAcrossHourDayAndYearWithoutLosingMilliseconds() {
        val rows = splitListeningHours(instant("2025-12-31T23:59:58Z"), 5000, utc)
        assertEquals(listOf(ListeningHourSlice("2025-12-31", 23, 2000), ListeningHourSlice("2026-01-01", 0, 3000)), rows)
        assertEquals(5000L, rows.sumOf { it.durationMs })
    }

    @Test fun daylightSavingSpringSkipsMissingHourAndAutumnRetainsRepeatedHour() {
        val zone = ZoneId.of("Europe/Oslo")
        val spring = splitListeningHours(instant("2026-03-29T01:59:58+01:00"), 5000, zone)
        assertEquals(listOf(1, 3), spring.map { it.hour })
        val autumn = splitListeningHours(instant("2026-10-25T02:59:58+02:00"), 5000, zone)
        assertEquals(listOf(2, 2), autumn.map { it.hour })
        assertEquals(5000L, autumn.sumOf { it.durationMs })
    }

    @Test fun pausesAreNotFilledAndStoredHourSurvivesTimeZoneChanges() {
        val rows = listOf(
            ListeningSession("same", "book", "Book", instant("2026-12-12T09:59:00Z"), 3000, today.toString(), 9),
            ListeningSession("same", "book", "Book", instant("2026-12-12T11:00:00Z"), 2000, today.toString(), 11))
        val hours = listeningStartHours(ListeningActivityState(sessions = rows), ListeningPeriod.WEEK, today, ZoneId.of("America/New_York"))
        assertEquals(5000L, hours.sumOf { it.durationMs })
        assertEquals(3000L, hours.single { it.weekday == 5 && it.hour == 9 }.durationMs)
        assertEquals(0L, hours.single { it.weekday == 5 && it.hour == 10 }.durationMs)
    }

    @Test fun legacySessionsUseStartHourAndRecordedWeekdayWithoutFabricatedSpread() {
        val row = ListeningSession("legacy", "book", "Book", instant("2026-12-11T23:30:00Z"), 7200000, "2026-12-12")
        val hours = listeningStartHours(ListeningActivityState(sessions = listOf(row)), ListeningPeriod.WEEK, today, utc)
        assertEquals(7200000L, hours.single { it.weekday == 5 && it.hour == 23 }.durationMs)
        assertEquals(1, hours.count { it.durationMs > 0 })
        assertTrue(listeningStartHours(ListeningActivityState(sessions = listOf(row.copy(day = "2026-11-01"))), ListeningPeriod.WEEK, today, utc).all { it.durationMs == 0L })
    }

    @Test fun durationDoesNotRoundAwaySelectedTime() {
        assertEquals("1h 2m 3s", exactListeningDuration(3723004))
        assertEquals("<1s", exactListeningDuration(500))
        assertEquals("0 seconds", exactListeningDuration(0))
    }
    @Test fun recentSessionsCoalesceHoursAndDaysPreservingRealStartAndMeasuredTotal() {
        val rows = listOf(
            ListeningSession("same", "book", "Book", instant("2026-12-11T23:59:00Z"), 3000, "2026-12-11", 23),
            ListeningSession("same", "book", "Book", instant("2026-12-12T00:00:00Z"), 2000, "2026-12-12", 0))
        val summary = recentListeningSessions(ListeningActivityState(sessions = rows), ListeningPeriod.WEEK, today).single()
        assertEquals(5000L, summary.durationMs)
        assertEquals(rows.first().startedAt, summary.startedAt)
        assertEquals("book", summary.bookId)
    }

}
