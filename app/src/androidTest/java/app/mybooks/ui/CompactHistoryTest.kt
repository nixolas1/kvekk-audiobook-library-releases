package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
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
            AppTheme(ThemeMode.DARK) { ProfileBookHistory(book, book.id, { position.value }, chapters, {}, {}, true) }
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

    @Test fun returnFromStoppedRefreshesOnFirstDelayedPlaybackPositionWithoutTenSecondWait() {
        lateinit var registry: LifecycleRegistry
        val owner = object : LifecycleOwner { override val lifecycle: Lifecycle get() = registry }
        val position = mutableStateOf(current)
        compose.runOnUiThread { registry = LifecycleRegistry(owner).apply { currentState = Lifecycle.State.STARTED } }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                AppTheme(ThemeMode.DARK) {
                    ProfileBookHistory(book, book.id, { position.value }, chapters, {}, {}, playing = true)
                }
            }
        }
        compose.onNodeWithContentDescription("Go to Rewind 35s").assertIsDisplayed()
        compose.onNodeWithContentDescription("Already here").assertIsNotEnabled()
        compose.mainClock.autoAdvance = false
        // Background while playback keeps running, then return before the first fresh position arrives.
        compose.runOnUiThread { registry.currentState = Lifecycle.State.CREATED }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnUiThread { registry.currentState = Lifecycle.State.STARTED }
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithContentDescription("Go to Rewind 35s").assertIsDisplayed()
        compose.onNodeWithContentDescription("Already here").assertIsNotEnabled()
        // First real position delivered after ON_START updates labels promptly without waiting 10 s.
        compose.runOnUiThread { position.value = current.copy(positionMs = current.positionMs + 45_000) }
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithContentDescription("Go to Rewind 1m 20s").assertIsDisplayed()
        compose.onNodeWithContentDescription("Go to Rewind 45s").assertIsDisplayed()
        compose.onNodeWithContentDescription("Go to Rewind 35s").assertDoesNotExist()
        compose.onNodeWithContentDescription("Already here").assertDoesNotExist()
        // Subsequent continuous ticks retain the calm 10-second cadence.
        compose.runOnUiThread { position.value = current.copy(positionMs = current.positionMs + 46_000) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("Go to Rewind 1m 20s").assertIsDisplayed()
        compose.onNodeWithContentDescription("Go to Rewind 1m 21s").assertDoesNotExist()
        // Complete the 10-second window after the prompt refresh.
        compose.mainClock.advanceTimeBy(9_200)
        compose.onNodeWithContentDescription("Go to Rewind 1m 21s").assertIsDisplayed()
    }

    @Test fun pausedSeekRefreshesReturnLabelWithoutWaitingForTicker() {
        val position = androidx.compose.runtime.mutableStateOf(current)
        compose.setContent {
            AppTheme(ThemeMode.DARK) { ListeningHistorySheet(book, position.value, chapters, {}, {}, playing = false) }
        }
        compose.onNodeWithContentDescription("Go to Rewind 35s").assertIsDisplayed()
        compose.runOnUiThread { position.value = current.copy(positionMs = current.positionMs + 10_000) }
        compose.onNodeWithContentDescription("Go to Rewind 45s").assertIsDisplayed()
        compose.onNodeWithContentDescription("Go to Rewind 35s").assertDoesNotExist()
    }

    @Test fun profileReadsLivePositionOnlyForOpenActiveHistoryAndUpdatesPausedDirection() {
        val activity = ListeningActivityRepository.get(app)
        kotlinx.coroutines.runBlocking { activity.checkpoint() }
        @Suppress("UNCHECKED_CAST")
        val fixtureActivity = activity.state as kotlinx.coroutines.flow.MutableStateFlow<ListeningActivityState>
        val position = androidx.compose.runtime.mutableStateOf(current)
        var reads = 0
        var profileCompositions = 0
        try {
            compose.setContent { AppTheme(ThemeMode.DARK) {
                ProfileScreen({}, {}, {}, books = listOf(book), activeBookId = book.id,
                    current = { reads++; position.value }, chapters = chapters, onReturn = { returned = it },
                    updateNotice = { androidx.compose.runtime.SideEffect { profileCompositions++ } })
            } }
            // Let the real Profile subscriber refresh the ledger before adding a nonpersistent session fixture.
            kotlinx.coroutines.runBlocking { activity.checkpoint() }
            compose.runOnIdle {
                val now = System.currentTimeMillis()
                fixtureActivity.value = fixtureActivity.value.copy(sessions = fixtureActivity.value.sessions +
                    ListeningSession("compact-history-profile-session", book.id, book.title, now - 5_000, 5_000,
                        LocalDate.now().toString()))
            }
            compose.runOnIdle { assertEquals(0, reads) }
            compose.onNodeWithText("History", substring = false).performClick()
            compose.runOnIdle { assertEquals(0, reads) }
            // The book row is below the heatmaps and may not have been composed by the LazyColumn yet.
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Events for ${book.title}"))
            compose.onNodeWithContentDescription("Events for ${book.title}").performClick()
            compose.onNodeWithContentDescription("Go to Rewind 35s").assertIsDisplayed()
            var before = 0
            compose.runOnIdle { before = profileCompositions; position.value = current.copy(positionMs = 67_180_000) }
            compose.onNodeWithContentDescription("Go to Forward 20s").assertIsDisplayed()
            compose.runOnIdle { assertEquals("Position reads must stay in the open history scope", before, profileCompositions) }
            compose.runOnIdle { position.value = current.copy(positionMs = 67_200_000) }
            compose.onNodeWithContentDescription("Already here").assertIsNotEnabled()
            compose.runOnIdle { position.value = current }
            DesignCapture.capture(compose, "review-profile-live-history-dark", hasContentDescription("Go to Rewind 35s"),
                "Profile history reads live paused position; synthetic activity/event fixture, no playback claim",
                ThemeMode.DARK, "listener-sleep-history", "full-screen")
            compose.onNodeWithContentDescription("Go to Rewind 35s").performClick()
            assertEquals(67_200_000L, returned!!.returnPosition.positionMs)
        } finally {
            // Reload the unchanged ledger, removing only the in-memory UI fixture.
            kotlinx.coroutines.runBlocking { activity.checkpoint() }
        }
    }

    @Test fun otherBookProfileHistoryDoesNotReadActivePositionOrOfferSeek() {
        var reads = 0
        compose.setContent { AppTheme(ThemeMode.DARK) {
            ProfileBookHistory(book, "other-book", { reads++; current }, chapters, { returned = it }, {}, true)
        } }
        compose.onNodeWithText("Open this book in the player to return to an event.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Go to Rewind 35s").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, reads); assertNull(returned) }
    }

    @Test fun returnDirectionFollowsCurrentPlaybackPosition() {
        show(HistoryPosition(0, 67_180_000, "Chapter 153: A New Dawn"))
        compose.onNodeWithContentDescription("Go to Forward 20s").performScrollTo().assertIsDisplayed()
    }
}
