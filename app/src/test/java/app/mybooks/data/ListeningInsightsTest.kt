package app.mybooks.data

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ListeningInsightsTest {
    private val today = LocalDate.parse("2026-12-03")
    private fun session(id: String, day: String, book: String = "book", duration: Long = 1_000) =
        ListeningSession(id, book, "Recorded title", 0, duration, day)
    private fun finish(day: String, book: String = "book", kind: String = "playback") =
        ListeningCompletion("work", day, kind, book, "Finished title")

    @Test fun selectedFinishUsesEarlierRecordedStartAndCountsMidnightSessionOnce() {
        val state = ListeningActivityState(sessions = listOf(
            session("one", "2026-11-20"), session("two", "2026-12-02"), session("two", "2026-12-03")),
            completions = listOf(finish("2026-12-03")))
        val result = listeningInsights(state, emptyList(), ListeningPeriod.WEEK, today)
        assertEquals(14L, result.finishedBooks.single().calendarDays)
        assertEquals(2, result.finishedBooks.single().sessionCount)
        assertEquals(14.0, result.averageDaysToFinish!!, 0.0)
        assertEquals(1, result.activity.single().sessionCount)
        assertEquals(2, result.activity.single().activeDays)
        assertEquals(2_000L, result.activity.single().durationMs)
    }

    @Test fun previousCompletionBoundsRereadAndManualMarksAreExcluded() {
        val state = ListeningActivityState(sessions = listOf(session("old", "2026-11-01"),
            session("new", "2026-12-02")), completions = listOf(finish("2026-11-15"),
            finish("2026-12-01", kind = "manual"), finish("2026-12-03")))
        val result = listeningInsights(state, emptyList(), ListeningPeriod.ALL, today)
        assertEquals(1, result.finishedBooks.size)
        assertEquals(2L, result.finishedBooks.single().calendarDays)
        assertEquals(1, result.finishedBooks.single().sessionCount)
    }

    @Test fun unknownLegacyFinishNeverInventsElapsedDaysOrSessionsInAverage() {
        val state = ListeningActivityState(completions = listOf(finish("2026-12-03")))
        val result = listeningInsights(state, emptyList(), ListeningPeriod.ALL, today)
        assertEquals("Finished title", result.finishedBooks.single().title)
        assertNull(result.finishedBooks.single().calendarDays)
        assertNull(result.averageDaysToFinish)
        assertNull(result.averageSessionsPerBook)
    }

    @Test fun periodAndFutureFiltersKeepCompactActivityAccurateBeyondOneHundredSessions() {
        val rows = (0..149).map { session("s$it", "2026-12-02") } +
            session("future", "2026-12-04") + session("old", "2026-10-01")
        val result = listeningInsights(ListeningActivityState(sessions = rows), emptyList(), ListeningPeriod.WEEK, today)
        assertEquals(150, result.activity.single().sessionCount)
        assertEquals(150_000L, result.activity.single().durationMs)
        assertTrue(result.finishedBooks.isEmpty())
    }

    @Test fun sameDayRereadUsesCompletionInstantsAndExcludesLaterReplay() {
        val day = "2026-12-03"
        val state = ListeningActivityState(sessions = listOf(
            session("first", day).copy(startedAt = 1000),
            session("second", day).copy(startedAt = 4000),
            session("later", day).copy(startedAt = 8000)),
            completions = listOf(finish(day).copy(completedAt = 2500, sessionId = "first"),
                finish(day).copy(completedAt = 6000, sessionId = "second")))
        val finish = listeningInsights(state, emptyList(), ListeningPeriod.WEEK, today).finishedBooks.single()
        assertEquals(1L, finish.calendarDays)
        assertEquals(1, finish.sessionCount)
        assertEquals(1000L, finish.durationMs)
    }

    @Test fun legacyFinishingSessionExcludesLaterSameDayPlayback() {
        val day = "2026-12-03"
        val state = ListeningActivityState(sessions = listOf(
            session("finish", day).copy(startedAt = 1000),
            session("replay", day).copy(startedAt = 4000)),
            completions = listOf(finish(day).copy(sessionId = "finish")))
        assertEquals(1, listeningInsights(state, emptyList(), ListeningPeriod.WEEK, today).finishedBooks.single().sessionCount)
    }

    @Test fun legacyAutomaticIdsPreserveColonContainingRecordingIds() {
        assertEquals("source:book:id", legacyCompletionBookId("automatic:12345678-1234-1234-1234-123456789012:source:book:id"))
        assertNull(legacyCompletionBookId("manual:book"))
    }
}
