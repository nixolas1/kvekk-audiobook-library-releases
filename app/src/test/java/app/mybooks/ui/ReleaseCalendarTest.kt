package app.mybooks.ui

import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseCalendarTest {
    @Test fun waitsForLocalMidnightRatherThanElapsed24Hours() {
        assertEquals(30_000L, millisUntilReleaseDayBoundary(ZonedDateTime.parse("2026-11-09T23:59:30+01:00[Europe/Oslo]")))
    }
    @Test fun calendarBoundaryHandlesShortAndLongDaylightSavingDays() {
        assertEquals(23 * 3_600_000L, millisUntilReleaseDayBoundary(ZonedDateTime.parse("2026-03-29T00:00:00+01:00[Europe/Oslo]")))
        assertEquals(25 * 3_600_000L, millisUntilReleaseDayBoundary(ZonedDateTime.parse("2026-10-25T00:00:00+02:00[Europe/Oslo]")))
    }
}
