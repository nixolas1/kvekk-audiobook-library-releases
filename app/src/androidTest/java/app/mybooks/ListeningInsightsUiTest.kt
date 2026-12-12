package app.mybooks

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.playback.ListeningEvent
import app.mybooks.playback.ListeningHistory
import app.mybooks.playback.PlaybackConnection
import app.mybooks.ui.AppTheme
import app.mybooks.ui.MyAudiobooks
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assume.assumeTrue

/** Full native Profile navigation; sample records prove presentation, never audio output. */
class ListeningInsightsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val ledger get() = ListeningActivityRepository.get(app)
    private var playback: PlaybackConnection? = null
    private var original: ListeningSettings? = null
    private val finished = Book(id = "insight-finished", title = "The Secret Garden", author = "Frances Hodgson Burnett", finished = true)
    private val ongoing = Book(id = "insight-ongoing", title = "A Journey to the Centre of the Earth", author = "Jules Verne")
    private val today = LocalDate.now()
    private fun at(daysAgo: Long) = today.minusDays(daysAgo).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun seed(book: Book, minutes: Int, daysAgo: Long) {
        repeat(minutes * 12) { index -> ledger.recordInterval(book.id, 5_000, at(daysAgo) + index * 5_000L) }
        ledger.flush()
    }
    private fun seedAt(book: Book, day: LocalDate, hour: Int, minute: Int, seconds: Int, startSecond: Int = 0) {
        val start = day.atTime(hour, minute, startSecond).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        repeat(seconds / 5) { index -> ledger.recordInterval(book.id, 5_000, start + index * 5_000L) }
        ledger.flush()
    }
    @Test fun heatmapsUseExactRecordedDaysAndSelectableHours() {
        val previousYear = LocalDate.of(today.year - 1, 12, 31)
        val yesterday = today.minusDays(if (today.minusDays(1) == previousYear) 2 else 1)
        seedAt(ongoing, today, 9, 0, 90)
        seedAt(ongoing, yesterday, 18, 0, 125)
        // Synthetic measured intervals span the year boundary; each side gets only its 30 seconds.
        seedAt(finished, previousYear, 23, 59, 60, startSecond = 30)
        (1..60).forEach { index ->
            val day = today.minusDays(index * 5L)
            if (day != previousYear && day != previousYear.plusDays(1))
                seedAt(ongoing, day, listOf(6, 12, 21, 23)[index % 4], 0, 30 + index % 10 * 30)
        }
        runBlocking { ledger.checkpoint() }
        openHistory(ThemeMode.DARK)
        compose.onNodeWithTag("listening-calendar").performScrollTo()
        compose.onNodeWithTag("listening-day-$today").performScrollTo().performClick()
        compose.onNodeWithTag("listening-day-selection").performScrollTo().assertTextContains(if (today == previousYear.plusDays(1)) "2m" else "1m 30s", substring = true)
        DesignCapture.capture(compose, "history-heatmaps-calendar-walnut", hasTestTag("listening-day-selection"),
            "Actual Profile history, selected current day from synthetic 90-second measured sample", ThemeMode.DARK, "history-heatmaps")
        compose.onNodeWithContentDescription("Previous listening year").performScrollTo().performClick()
        compose.onNodeWithTag("listening-day-$previousYear").performScrollTo().performClick()
        compose.onNodeWithTag("listening-day-selection").performScrollTo().assertTextContains("30s", substring = true)
        DesignCapture.capture(compose, "history-heatmaps-previous-year-walnut", hasTestTag("listening-day-selection"),
            "Actual Profile history, retained previous-year day receives only its 30 measured seconds", ThemeMode.DARK, "history-heatmaps")
        compose.onNodeWithContentDescription("Next listening year").performScrollTo().performClick()
        compose.onNode(hasText("Last 7 days") and hasClickAction()).performScrollTo().performClick()
        compose.onNode(hasText("All retained") and hasClickAction()).performClick()
        compose.onNodeWithTag("listening-hours").performScrollTo()
        val slot = "listening-hour-${yesterday.dayOfWeek.value - 1}-18"
        compose.onNodeWithTag(slot).performScrollTo().performClick()
        compose.onNodeWithTag("listening-hour-selection").performScrollTo().assertTextContains("2m 5s", substring = true)
        DesignCapture.capture(compose, "history-heatmaps-hours-walnut", hasTestTag("listening-hour-selection"),
            "Actual Profile history, selected weekday/hour from synthetic 125-second measured sample", ThemeMode.DARK, "history-heatmaps")
    }
    @Before fun setup() {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        original = app.preferences.state.value
        runBlocking {
            ledger.clear(); ledger.setEnabled(true)
            app.library.dao.allBooks().forEach { app.library.dao.removeBook(it) }
            app.library.dao.save(finished); app.library.dao.save(ongoing)
        }
        ListeningHistory.get(app).beginPlayback(finished.id)
        compose.runOnUiThread { compose.activity.enableEdgeToEdge(); playback = PlaybackConnection(app) }
        app.welcome.finish(skipped = true)
    }
    @After fun cleanup() {
        if (app.packageName != "app.mybooks.redesignqa") return
        compose.runOnUiThread { playback?.release() }
        original?.let(app.preferences::update)
        runBlocking { ledger.clear(); app.library.dao.removeBook(finished); app.library.dao.removeBook(ongoing) }
        ListeningHistory.get(app).removeBook(finished.id)
    }
    private fun openHistory(theme: ThemeMode) {
        app.preferences.update(app.preferences.state.value.copy(theme = theme))
        compose.setContent { AppTheme(theme) { MyAudiobooks(app, playback!!) } }
        DesignCapture.awaitDisplayed(compose, hasText("Profile") and hasClickAction())
        compose.onNode(hasText("Profile") and hasClickAction()).performClick()
        DesignCapture.awaitDisplayed(compose, hasText("History") and hasClickAction())
        compose.onNode(hasText("History") and hasClickAction()).performClick()
        DesignCapture.awaitDisplayed(compose, hasText("Listening history"))
    }
    @Test fun populatedHistoryShowsRetainedFinishSpanPeriodsAndPlayerEvents() {
        seed(finished, 20, 13)
        seed(finished, 30, 3)
        seed(finished, 40, 0)
        ledger.recordCompletion(finished, automatic = true, at = at(0) + 40 * 60_000)
        seed(ongoing, 25, 1)
        runBlocking { ledger.checkpoint() }
        val insights = listeningInsights(ledger.state.value, listOf(finished, ongoing), ListeningPeriod.WEEK, today)
        Assert.assertEquals(14L, insights.finishedBooks.single().calendarDays)
        Assert.assertEquals(3, insights.finishedBooks.single().sessionCount)
        Assert.assertEquals(95 * 60_000L, listeningTotals(ledger.state.value, ListeningPeriod.WEEK, today).durationMs)
        ListeningHistory.get(app).append(ListeningEvent(bookId = finished.id, action = "Paused", trackIndex = 0, positionMs = 60_000, chapter = "Chapter 1"))
        openHistory(ThemeMode.DARK)
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Finished books"))
        compose.onNodeWithText("Finished books").assertIsDisplayed()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("14 days to finish · 3 sessions · 1h 30m listened"))
        compose.onNodeWithText("14 days to finish · 3 sessions · 1h 30m listened").assertIsDisplayed()
        DesignCapture.capture(compose, "history-insights-populated-walnut", hasText("14 days to finish · 3 sessions · 1h 30m listened"),
            "Actual Profile history: synthetic finished and ongoing books, previous-period session contributes 14-day finish span", ThemeMode.DARK, "listening-insights")
        compose.onNode(hasScrollToNodeAction()).performScrollToIndex(0)
        compose.onNode(hasText("Last 7 days") and hasClickAction()).performClick()
        compose.onNode(hasText("Last 30 days") and hasClickAction()).performClick()
        compose.onNodeWithText("1h 55m listened · 1 book finished").assertIsDisplayed()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("14 days to finish · 3 sessions · 1h 30m listened"))
        compose.onNodeWithText("14 days to finish · 3 sessions · 1h 30m listened").assertIsDisplayed()
        DesignCapture.capture(compose, "history-insights-month-walnut", hasText("14 days to finish · 3 sessions · 1h 30m listened"),
            "Actual Profile history switched to 30-day period", ThemeMode.DARK, "listening-insights")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("Events for ${ongoing.title}"))
        DesignCapture.capture(compose, "history-insights-activity-walnut", hasText(ongoing.title),
            "Actual Profile history scrolled to period activity and long-title ongoing book", ThemeMode.DARK, "listening-insights")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("Events for ${finished.title}"))
        compose.onAllNodesWithContentDescription("Events for ${finished.title}").onFirst().performClick()
        DesignCapture.awaitDisplayed(compose, hasText("Paused"))
        compose.onNodeWithText("Open this book in the player to return to an event.").assertIsDisplayed()
        DesignCapture.capture(compose, "history-insights-events-walnut", hasText("Paused"),
            "Actual per-book player journal reached from Profile insights; inactive book cannot seek", ThemeMode.DARK, "listening-insights")
    }
    @Test fun emptyHistoryKeepsFinishedLibraryFlagsOutOfInsights() {
        openHistory(ThemeMode.LIGHT)
        compose.onAllNodesWithText("No listening recorded in this period.").onLast().assertIsDisplayed()
        compose.onNodeWithText("Try another period or play a book to start tracking.").assertIsDisplayed()
        compose.onNodeWithText("0 min listened · 0 books finished").assertDoesNotExist()
        DesignCapture.capture(compose, "history-insights-empty-parchment", hasText("Listening history"),
            "Actual Profile history with finished library flag and no measured playback", ThemeMode.LIGHT, "listening-insights")
        compose.onNodeWithTag("listening-calendar").performScrollTo()
        compose.onNodeWithTag("listening-day-$today").performScrollTo().performClick()
        compose.onNodeWithTag("listening-day-selection").performScrollTo().assertTextContains("0 seconds", substring = true)
        DesignCapture.capture(compose, "history-heatmaps-empty-calendar-parchment", hasTestTag("listening-day-selection"),
            "Actual Profile history, zero-recording calendar day remains inspectable", ThemeMode.LIGHT, "history-heatmaps")
        compose.onNodeWithText("No timed listening recorded in this period.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("listening-hours").assertDoesNotExist()
        DesignCapture.capture(compose, "history-heatmaps-empty-hours-parchment", hasText("No timed listening recorded in this period."),
            "Actual Profile history, no timed listening keeps an explicit empty state", ThemeMode.LIGHT, "history-heatmaps")
    }
}
