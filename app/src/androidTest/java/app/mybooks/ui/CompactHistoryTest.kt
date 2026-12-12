package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import java.time.LocalDate
import java.time.ZoneId
import app.mybooks.playback.*
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File

/** Presentation fixtures complement real-engine return tests in ListenerRedesignTest. */
class CompactHistoryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val book = Book(id = "compact-history-fixture", title = "The Maelstrom",
        tracks = listOf(AudioTrack("file:///fixture.wav", "Chapters", 80_000_000)))
    private val chapters = listOf(
        AudioChapter("Chapter 152: Blood Brothers", 0, 66_000_000, 67_150_000),
        AudioChapter("Chapter 153: A New Dawn", 0, 67_150_000, 68_000_000),
    )
    private val current = HistoryPosition(0, 67_235_000, "Chapter 153: A New Dawn")
    private val history get() = ListeningHistory.get(app)
    private var returned: ListeningEvent? = null
    @Before fun setup() {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        history.removeBook(book.id); history.beginPlayback(book.id)
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        val now = System.currentTimeMillis()
        history.append(ListeningEvent(bookId = book.id, action = "Chapter changed", occurredAt = now - 180_000,
            trackIndex = 0, positionMs = 67_180_000, chapter = "Chapter 153: A New Dawn",
            before = HistoryPosition(0, 67_140_000, "Chapter 152: Blood Brothers")))
        history.append(ListeningEvent(bookId = book.id, action = "Chapter selected", occurredAt = now - 120_000,
            trackIndex = 0, positionMs = 67_200_000, chapter = "Chapter 153: A New Dawn",
            before = HistoryPosition(0, 67_100_000, "Chapter 152: Blood Brothers")))
        history.append(ListeningEvent(bookId = book.id, action = "Seek", occurredAt = now - 60_000,
            trackIndex = 0, positionMs = 67_230_000, chapter = "Chapter 153: A New Dawn",
            before = HistoryPosition(0, 67_200_000, "Chapter 153: A New Dawn")))
        history.append(ListeningEvent(bookId = book.id, action = "Restored from history", occurredAt = now - 30_000,
            trackIndex = 0, positionMs = 67_235_000, chapter = "Chapter 153: A New Dawn",
            before = HistoryPosition(0, 67_230_000, "Chapter 153: A New Dawn")))
        history.append(ListeningEvent(bookId = book.id, action = "Paused", occurredAt = now,
            trackIndex = 0, positionMs = 67_235_000, chapter = "Chapter 153: A New Dawn", remainingMs = 42_000,
            before = HistoryPosition(0, 67_235_000, "Chapter 153: A New Dawn")))
    }
    @After fun cleanup() { if (app.packageName == "app.mybooks.redesignqa") history.removeBook(book.id) }
    private fun show(currentPosition: HistoryPosition = current) = compose.setContent {
        AppTheme(ThemeMode.DARK) { ListeningHistorySheet(book, currentPosition, chapters, { returned = it }, {}) }
    }
    private fun screenshot(name: String) {
        compose.waitForIdle(); InstrumentationRegistry.getInstrumentation().waitForIdleSync(); Thread.sleep(350)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.getExternalFilesDir(null), "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    @Test fun sessionCardsKeepClockColumnSleepReturnAndSavedDestinations() {
        history.removeBook(book.id); history.beginPlayback(book.id)
        val today = LocalDate.now()
        fun at(day: LocalDate, hour: Int, minute: Int) = day.atTime(hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val older = ListeningEvent(id = "night-start", bookId = book.id, action = "Resumed",
            occurredAt = at(today.minusDays(1), 22, 10), trackIndex = 0, positionMs = 67_180_000, chapter = "Chapter 153: A New Dawn")
        val timer = older.copy(id = "timer-ended", action = "Stopped by sleep timer", occurredAt = at(today.minusDays(1), 22, 40), positionMs = 67_210_000)
        val resumed = older.copy(id = "morning-start", action = "Resumed", occurredAt = at(today, 7, 52), positionMs = 67_210_000)
        val seek = resumed.copy(id = "morning-seek", action = "Seek", occurredAt = at(today, 8, 1), positionMs = 67_240_000,
            before = HistoryPosition(0, 67_210_000, "Chapter 153: A New Dawn"))
        val paused = resumed.copy(id = "morning-pause", action = "Paused", occurredAt = at(today, 8, 15), positionMs = 67_240_000)
        listOf(older, timer, resumed, seek, paused).forEach { history.append(it) }
        val sleep = LastSleepSession(book.id, older.positionMs, timer.positionMs, timer.occurredAt)
        var returnedSleep: LastSleepSession? = null
        compose.setContent { AppTheme(ThemeMode.DARK) {
            ListeningHistorySheet(book, current, chapters, { returned = it }, {}, sleep, { returnedSleep = it })
        } }
        compose.onNodeWithText("This morning").assertIsDisplayed()
        val clock = compose.onNodeWithTag("history-clock-morning-pause").fetchSemanticsNode().boundsInRoot
        val action = compose.onNodeWithText("Paused").fetchSemanticsNode().boundsInRoot
        assertTrue("Clock has an independent leading column", clock.right < action.left)
        DesignCapture.capture(compose, "history-session-morning-walnut", hasText("This morning"),
            "Native shared book journal with synthetic morning pause, seek and resume; distinct clock column", ThemeMode.DARK, "history-sessions")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Last night"))
        compose.onNodeWithText("Back to where the timer started").performScrollTo().assertIsEnabled().performClick()
        assertEquals(sleep, returnedSleep)
        DesignCapture.capture(compose, "history-session-night-walnut", hasText("Back to where the timer started"),
            "Native shared book journal, synthetic previous-night sleep stop and preserved timer-start return", ThemeMode.DARK, "history-sessions")
        compose.onNode(hasContentDescription("Go to Rewind 25s") and hasAnyAncestor(hasTestTag("history-event-morning-seek"))).performScrollTo().performClick()
        assertEquals("morning-seek", returned!!.id)
        assertEquals(67_210_000L, returned!!.returnPosition.positionMs)
    }

    @Test fun inactiveProfileJournalDoesNotClaimLinkedAudioIsMissing() {
        compose.setContent { AppTheme(ThemeMode.LIGHT) {
            ListeningHistorySheet(book, current, chapters, {}, {}, allowReturn = false)
        } }
        compose.onNodeWithText("Open this book in the player to return to an event.").assertIsDisplayed()
        compose.onNodeWithText("This audio file is no longer linked.").assertDoesNotExist()
        compose.onNodeWithContentDescription("Go to Rewind 35s").assertIsNotEnabled()
    }

    @Test fun missingAudioKeepsSavedPositionsVisibleAndDisablesReturn() {
        val missing = book.copy(tracks = listOf(book.tracks.single().copy(uri = "missing:fixture")))
        compose.setContent { AppTheme(ThemeMode.LIGHT) {
            ListeningHistorySheet(missing, current, chapters, {}, {})
        } }
        compose.onAllNodesWithText("This audio file is no longer linked.").onFirst().assertIsDisplayed()
        compose.onNodeWithContentDescription("Go to Rewind 35s").assertIsNotEnabled()
    }

    @Test fun compactRowsShowTransitionsAndContextualContentSizedReturns() {
        show()
        compose.onNodeWithText("Latest").assertIsDisplayed()
        compose.onNodeWithText(book.title).assertDoesNotExist()
        compose.onNodeWithText("Newest first").assertDoesNotExist()
        compose.onNodeWithText("remaining", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Chapter changed").assertDoesNotExist()
        compose.onNodeWithText("+30s").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Chapter 152", substring = true).onFirst().performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Chapter 153", substring = true).onFirst().performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Already here").assertIsNotEnabled()
        val button = compose.onNodeWithContentDescription("Go to Rewind 35s")
        val width = button.fetchSemanticsNode().boundsInRoot.width
        val headerWidth = app.resources.displayMetrics.widthPixels
        assertTrue("Button should size to its label", width < headerWidth * .8f)
        screenshot("compact-history-walnut")
        button.performScrollTo().performClick()
        assertEquals("Seek", returned!!.action)
        assertEquals(67_200_000L, returned!!.returnPosition.positionMs)
    }
    @Test fun chapterReturnShowsChapterLocalTimeAndKeepsPreActionPosition() {
        show()
        compose.onNodeWithContentDescription("Go to Chapter 152 · 18:20").performScrollTo().assertIsDisplayed().performClick()
        assertEquals("Chapter selected", returned!!.action)
        assertEquals(67_100_000L, returned!!.returnPosition.positionMs)
        screenshot("compact-history-return")
    }

    @Test fun historyRestoreAlsoReturnsToItsPreActionPosition() {
        show()
        compose.onNodeWithContentDescription("Go to Rewind 5s").performScrollTo().assertIsDisplayed().performClick()
        assertEquals("Restored from history", returned!!.action)
        assertEquals(67_230_000L, returned!!.returnPosition.positionMs)
    }

    @Test fun returnLabelsRefreshEveryTenSecondsDuringPlayback() {
        val position = androidx.compose.runtime.mutableStateOf(current)
        compose.setContent {
            AppTheme(ThemeMode.DARK) { ListeningHistorySheet(book, position.value, chapters, {}, {}) }
        }
        compose.onNodeWithContentDescription("Go to Rewind 35s").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { position.value = current.copy(positionMs = current.positionMs + 1_000) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("Go to Rewind 35s").assertIsDisplayed()
        compose.onNodeWithContentDescription("Go to Rewind 36s").assertDoesNotExist()
        compose.runOnUiThread { position.value = current.copy(positionMs = current.positionMs + 10_000) }
        compose.mainClock.advanceTimeBy(10_000)
        compose.onNodeWithContentDescription("Go to Rewind 45s").assertIsDisplayed()
    }

    @Test fun returnDirectionFollowsCurrentPlaybackPosition() {
        show(HistoryPosition(0, 67_180_000, "Chapter 153: A New Dawn"))
        compose.onNodeWithContentDescription("Go to Forward 20s").performScrollTo().assertIsDisplayed()
    }
}
