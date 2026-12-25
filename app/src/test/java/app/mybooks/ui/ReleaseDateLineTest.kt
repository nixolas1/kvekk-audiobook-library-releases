package app.mybooks.ui

import app.mybooks.sources.*
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class ReleaseDateLineTest {
    private val today = LocalDate.of(2026, 11, 14)
    private val quantity = { id: Int, n: Int -> if (id == app.mybooks.R.plurals.release_in_days) "$n day" + if (n == 1) "" else "s" else "$n days ago" }
    private fun entry(date: String?, available: Boolean = false) = ReleaseEntry("k", "k",
        CatalogBook("audible", "k", "T", "A"), "US", date, releasePrecision(date), "Following A", true, 1, available)
    private fun line(date: String?, locale: Locale = Locale.ENGLISH, available: Boolean = false) = releaseDateLine(entry(date, available), today, locale, quantity)

    @Test fun futureDaysShowCountThenAbbreviatedDate() {
        assertEquals("4 days · Nov 18th", line("2026-11-18"))
        assertEquals("11 days · Nov 25th", line("2026-11-25"))
    }
    @Test fun nonCurrentYearIsPreserved() = assertEquals("59 days · Jan 12th, 2027", line("2027-01-12"))
    @Test fun todayAndTomorrowUseWordsNotCountdowns() {
        assertEquals("Tomorrow · Nov 15th", line("2026-11-15"))
        assertEquals("Scheduled for today · Nov 14th", line("2026-11-14"))
        assertEquals("Available today · Nov 14th", line("2026-11-14", available = true))
    }
    @Test fun passedDateShowsElapsedDaysWithoutClaimingAvailability() = assertEquals("2 days ago · Nov 12th", line("2026-11-12"))
    @Test fun recentReleaseCopyCombinesElapsedDaysAndReleaseDate() =
        assertEquals("30 days ago · Oct 15th", line("2026-10-15"))
    @Test fun monthOnlyAndUnknownNeverInventADay() {
        assertEquals("December 2026", line("2026-12"))
        assertEquals("Date to be announced", line(null))
        assertEquals("Date to be announced", line("2026-99-99"))
    }
    @Test fun localizedMonthDropsTheTrailingAbbreviationDot() = assertEquals("4 days · 18. nov", line("2026-11-18", Locale("nb", "NO")))
    @Test fun ordinalsHandleTeensAndUnits() {
        fun short(d: String) = releaseShortDate(LocalDate.parse(d), today, Locale.ENGLISH)
        assertEquals(listOf("Dec 1st", "Dec 2nd", "Dec 3rd", "Dec 4th"), listOf("2026-12-01", "2026-12-02", "2026-12-03", "2026-12-04").map(::short))
        assertEquals(listOf("Dec 11th", "Dec 12th", "Dec 13th"), listOf("2026-12-11", "2026-12-12", "2026-12-13").map(::short))
        assertEquals(listOf("Dec 21st", "Dec 22nd", "Dec 23rd", "Dec 30th"), listOf("2026-12-21", "2026-12-22", "2026-12-23", "2026-12-30").map(::short))
    }
    @Test fun displayDateLineKeepsShortDateNonBreakingAndLeavesUnknownUnchanged() {
        assertEquals("Released 3 days ago · Dec\u00a022nd", formatReleaseDateLineForDisplay("Released 3 days ago · Dec 22nd"))
        assertEquals("59 days · Jan\u00a012th,\u00a02027", formatReleaseDateLineForDisplay(line("2027-01-12")))
        assertEquals("4 days · 18.\u00a0nov", formatReleaseDateLineForDisplay(line("2026-11-18", Locale("nb", "NO"))))
        assertEquals("Dec\u00a022nd", formatReleaseDateLineForDisplay("Dec 22nd"))
        assertEquals("Jan\u00a012th,\u00a02027", formatReleaseDateLineForDisplay("Jan 12th, 2027"))
        assertEquals("18.\u00a0nov", formatReleaseDateLineForDisplay("18. nov"))
        assertEquals("December\u00a02026", formatReleaseDateLineForDisplay(line("2026-12")))
        assertEquals("Date to be announced", formatReleaseDateLineForDisplay(line(null)))
        assertEquals("Date to be announced", formatReleaseDateLineForDisplay("Date to be announced"))
    }
}
