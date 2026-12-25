package app.mybooks.ui

import java.time.ZonedDateTime
import java.time.LocalDate
import app.mybooks.sources.LanguageFilter
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.ReleaseEntry
import app.mybooks.sources.releasePrecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseCalendarTest {
    private val today = LocalDate.of(2026, 11, 9)
    private fun entry(key: String, date: String?, work: String = key, language: String? = "english", available: Boolean = false) =
        ReleaseEntry(key, work, CatalogBook("audible", key, key, "Author", language = language), "us", date,
            releasePrecision(date), "Following Author", true, 1, available)

    @Test fun waitsForLocalMidnightRatherThanElapsed24Hours() {
        assertEquals(30_000L, millisUntilReleaseDayBoundary(ZonedDateTime.parse("2026-11-09T23:59:30+01:00[Europe/Oslo]")))
    }
    @Test fun calendarBoundaryHandlesShortAndLongDaylightSavingDays() {
        assertEquals(23 * 3_600_000L, millisUntilReleaseDayBoundary(ZonedDateTime.parse("2026-03-29T00:00:00+01:00[Europe/Oslo]")))
        assertEquals(25 * 3_600_000L, millisUntilReleaseDayBoundary(ZonedDateTime.parse("2026-10-25T00:00:00+02:00[Europe/Oslo]")))
    }

    @Test fun recentWindowIncludesDayThirtyButExcludesDayThirtyOneAndReleasedKeepsHistory() {
        val day30 = entry("day30", today.minusDays(30).toString())
        val day4 = entry("day4", today.minusDays(4).toString())
        val day31 = entry("day31", today.minusDays(31).toString())
        val sections = agendaSections(listOf(day31, day30, day4), emptySet(), LanguageFilter(), { today })
        assertEquals(listOf("day4", "day30"), sections.recentlyReleased.map { it.key })
        assertTrue(sections.upcoming.isEmpty())
        assertEquals(listOf("day4", "day30", "day31"), sections.released.map { it.key })
        assertTrue(isRecentRelease(day30, today))
        assertFalse(isRecentRelease(day31, today))
    }

    @Test fun todayAvailabilityFutureMonthOnlyAndUnknownArePartitionedTruthfully() {
        val availableToday = entry("available-today", today.toString(), available = true)
        val scheduledToday = entry("scheduled-today", today.toString())
        val future = entry("future", today.plusDays(2).toString())
        val month = entry("month", "2026-12")
        val unknown = entry("unknown", null)
        val sections = agendaSections(listOf(unknown, month, future, scheduledToday, availableToday), emptySet(), LanguageFilter(), { today })
        assertEquals(listOf("available-today"), sections.recentlyReleased.map { it.key })
        assertEquals(listOf("scheduled-today", "future", "month", "unknown"), sections.upcoming.map { it.key })
        assertEquals(listOf("available-today"), sections.released.map { it.key })
        assertEquals(listOf("month"), agendaSections(listOf(month, unknown), emptySet(), LanguageFilter(), { today }, "2026-12").upcoming.map { it.key })
    }

    @Test fun eachSectionFiltersHiddenLanguageMonthAndKeepsTheNewestEditionPerWork() {
        val first = entry("first", "2026-11-08", work = "same")
        val duplicate = entry("duplicate", "2026-11-07", work = "same")
        val hidden = entry("hidden", "2026-11-06")
        val otherLanguage = entry("norwegian", "2026-11-05", language = "norwegian")
        val december = entry("december", "2026-12-01")
        val sections = agendaSections(listOf(first, duplicate, hidden, otherLanguage, december), setOf("hidden"),
            LanguageFilter(setOf("en"), includeUnknown = false), { today }, "2026-11")
        assertEquals(listOf("first"), sections.recentlyReleased.map { it.key })
        assertTrue(sections.upcoming.isEmpty())
        assertEquals(listOf("first"), sections.released.map { it.key })
    }

    @Test fun releasedEditionDoesNotHideTheSameWorksUpcomingEdition() {
        val released = entry("uk", today.minusDays(3).toString(), work = "series")
        val upcoming = entry("us", today.plusDays(7).toString(), work = "series")
        val sections = agendaSections(listOf(released, upcoming), emptySet(), LanguageFilter(), { today })
        assertEquals(listOf("uk"), sections.recentlyReleased.map { it.key })
        assertEquals(listOf("us"), sections.upcoming.map { it.key })
        assertEquals(listOf("uk"), sections.released.map { it.key })
    }
}
