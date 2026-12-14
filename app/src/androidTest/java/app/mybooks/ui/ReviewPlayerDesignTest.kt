@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.design.SleepFixtureState
import app.mybooks.playback.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.*

/** Native full-screen surface fixtures. Seeded position/session are visual examples, not playback evidence. */
class ReviewPlayerDesignTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private var connection: PlaybackConnection? = null
    private val book = Book(id = "review-player", title = "The Gift of Loot: A Long Title for Listening", author = "Fixture Author", tracks = listOf(AudioTrack("file:///fixture/book.m4b", "Chapter 12", durationMs = 1_800_000)))
    private val fixtureSleep = SleepState(chapterEndPositionMs = 1_800_000, chapterRemainingSeconds = 840,
        lastSession = LastSleepSession(book.id, 300_000, 900_000, System.currentTimeMillis()))
    private val multiChapterSleep = SleepState(
        chapterEndPositionMs = 1_800_000L,
        chapterRemainingSeconds = 840L,
        upcomingChapters = listOf(
            SleepChapterOption(1, 1_800_000L, 840L, 840L, "Chapter 12: The Crossing"),
            SleepChapterOption(2, 3_120_000L, 2_160L, 1_320L, "Chapter 13: Night Watch"),
            SleepChapterOption(3, 5_100_000L, 4_140L, 1_980L, "Chapter 14: The Return"),
            SleepChapterOption(4, 6_600_000L, 5_640L, 1_500L, "Chapter 15: Dawn"),
        ),
    )
    private val state = PlaybackState(bookId = book.id, title = book.title, trackName = "Chapter 12", positionMs = 960_000, durationMs = 1_800_000, trackIndex = 0, chapters = listOf(AudioChapter("Chapter 12", 0, 0, 1_800_000)), currentChapterIndex = 0, seekable = true)
    @Before fun setup() {
        check(app.packageName == "app.mybooks.redesignqa")
        compose.runOnUiThread { compose.activity.enableEdgeToEdge(); connection = PlaybackConnection(app, initialUiActive = false) }
        @Suppress("UNCHECKED_CAST")
        val playbackFlow = PlaybackConnection::class.java.getDeclaredField("mutable").apply { isAccessible = true }.get(connection) as MutableStateFlow<PlaybackState>
        val sleepFlow = SleepFixtureState(app.sleep)
        compose.runOnIdle {
            playbackFlow.value = state
            SleepController::class.java.getDeclaredField("lastSession").apply { isAccessible = true }.set(app.sleep, fixtureSleep.lastSession)
            sleepFlow.value = fixtureSleep
        }
    }
    @After fun cleanup() { compose.runOnUiThread { connection?.release() } }
    private fun themes(name: String, ready: SemanticsMatcher, beforeCapture: (() -> Unit)? = null, content: @Composable () -> Unit) {
        val theme = mutableStateOf(ThemeMode.LIGHT)
        compose.setContent { AppTheme(theme.value) { Surface(Modifier.fillMaxSize()) { Box(Modifier.fillMaxSize().safeDrawingPadding()) { content() } } } }
        beforeCapture?.invoke()
        DesignCapture.reviewThemes().forEach { (mode, suffix) ->
            compose.runOnIdle { theme.value = mode; app.preferences.update(app.preferences.state.value.copy(theme = mode)) }
            DesignCapture.capture(compose, "$name-$suffix", ready, "Native UI with synthetic book, position and timer-session fixture; no playback claim", mode, "review-player-20261108", "full-screen")
        }
    }
    @Test fun playerSleepBandThemes() = themes("review-player-sleep-band", hasContentDescription("Sleep timer, Sleep")) {
        PlayerPanel(app, requireNotNull(connection), state, book, 30, {}, {})
    }
    @Test fun localAndRemoteOriginLabels() {
        val selected = mutableStateOf(book)
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                PlayerPanel(app, requireNotNull(connection), state, selected.value, 30, {}, {})
            }
        } } }
        compose.onNodeWithTag("player-origin").assertDoesNotExist()
        DesignCapture.capture(compose, "listener-review-local-player-light", hasContentDescription("Bookmarks"),
            "Local file fixture has no origin label; synthetic paused state, no playback claim", ThemeMode.LIGHT, "listener-review", "full-screen")
        compose.runOnIdle { selected.value = book.copy(tracks = listOf(book.tracks.single().copy(uri = "https://audio.example.org/book.m4b"))) }
        compose.onNodeWithText("Streaming from audio.example.org").assertIsDisplayed()
        DesignCapture.capture(compose, "listener-review-stream-player-light", hasText("Streaming from audio.example.org"),
            "Remote HTTPS fixture labels its host; synthetic paused state, no playback/network claim", ThemeMode.LIGHT, "listener-review", "full-screen")
    }
    @Test fun quickBookmarkSavesThenOptionalEdit() {
        runBlocking { app.library.dao.save(book) }
        try {
            compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().safeDrawingPadding()) { PlayerPanel(app, requireNotNull(connection), state, book, 30, {}, {}) }
            } } }
            compose.onNodeWithContentDescription("Bookmarks").performClick()
            compose.onNodeWithContentDescription("Add a bookmark at the current position, 16:00").performClick()
            compose.waitUntil(10_000) { runBlocking { app.library.dao.allBookmarks().any { it.bookId == book.id } } }
            compose.onNodeWithText("Name").assertDoesNotExist()
            compose.onNodeWithText("Bookmark at 16:00").assertIsDisplayed()
            DesignCapture.capture(compose, "listener-review-bookmark-saved-light", hasText("Bookmark at 16:00"),
                "Add saved the captured 16:00 position immediately; optional Edit control remains", ThemeMode.LIGHT, "listener-review", "full-screen")
            compose.onNodeWithContentDescription("Close bookmarks").performClick()
            compose.onNodeWithContentDescription("Bookmarks").performClick()
            compose.onNodeWithText("Bookmark at 16:00").assertIsDisplayed()
            compose.onNodeWithContentDescription("Edit bookmark Bookmark at 16:00").performClick()
            compose.onNodeWithText("Name").assertIsFocused()
            DesignCapture.capture(compose, "listener-review-bookmark-edit-light", hasText("Note (optional)"),
                "Optional edit opens after saved bookmark; native keyboard focus on name", ThemeMode.LIGHT, "listener-review", "full-screen")
            compose.onNodeWithText("Name").performTextInput("My note")
            compose.onNodeWithText("Cancel").performClick()
            val saved = runBlocking { app.library.dao.allBookmarks().single { it.bookId == book.id } }
            org.junit.Assert.assertEquals(960_000L, saved.positionMs)
            org.junit.Assert.assertEquals("Bookmark at 16:00", saved.title)
            compose.onNodeWithContentDescription("Edit bookmark Bookmark at 16:00").performClick()
            compose.onNodeWithText("Name").performTextReplacement("A favorite passage")
            compose.onNodeWithText("Save").performClick()
            compose.waitUntil(10_000) { runBlocking { app.library.dao.allBookmarks().any { it.bookId == book.id && it.title == "A favorite passage" } } }
            compose.onNodeWithContentDescription("Close bookmarks").performClick()
            compose.onNodeWithContentDescription("Bookmarks").performClick()
            compose.onNodeWithText("A favorite passage").assertIsDisplayed()
            val renamed = runBlocking { app.library.dao.allBookmarks().single { it.bookId == book.id } }
            org.junit.Assert.assertEquals(saved.id, renamed.id)
            org.junit.Assert.assertEquals(saved.positionMs, renamed.positionMs)
        } finally { runBlocking {
            app.library.dao.allBookmarks().filter { it.bookId == book.id }.forEach { app.library.dao.deleteBookmark(it.id) }
            app.library.dao.removeBook(book)
        } }
    }
    @Test fun sleepSheetThemes() = themes("review-sleep-sheet", hasText("Start 30 min timer")) {
        PlayerPanel(app, requireNotNull(connection), state, book, 30, {}, {})
        SleepSheet(fixtureSleep, 30, {}, {}, {}, {}, {}, onChapterEnd = { true }, onReturnToStart = {})
    }
    @Test fun sleepSheetSelectsEndOfChapter() {
        var chapterStarted = false
        var dismissed = false
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface(Modifier.fillMaxSize()) { Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            PlayerPanel(app, requireNotNull(connection), state, book, 30, {}, {})
            SleepSheet(fixtureSleep, 30, { error("Chapter selection must not start a duration timer") },
                {}, {}, {}, { dismissed = true }, onChapterEnd = { chapterStarted = true; true })
        } } } }
        compose.onNodeWithText("End of chapter").performClick().assertIsSelected()
        compose.onNodeWithContentDescription("Sleep timer duration").assertDoesNotExist()
        DesignCapture.capture(compose, "review-sleep-end-of-chapter-selected-light", hasText("End of chapter"),
            "Native SleepSheet after selecting End of chapter; synthetic 840-second chapter remainder", ThemeMode.LIGHT,
            "review-player-chapter-selection", "full-screen")
        compose.onNodeWithText("Stop at end of chapter").performClick()
        compose.runOnIdle { Assert.assertTrue(chapterStarted); Assert.assertTrue(dismissed) }
    }
    @Test fun sleepSheetRetainsUnavailableChapterAndRejectsWithoutFallback() {
        val live = mutableStateOf(fixtureSleep.copy(lastSession = null))
        var durationStarts = 0
        var attempts = 0
        var dismissed = false
        compose.setContent { AppTheme(ThemeMode.DARK) { Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                PlayerPanel(app, requireNotNull(connection), state, book, 30, {}, {})
                SleepSheet(live.value, 30, { durationStarts++ }, {}, {}, {}, { dismissed = true },
                    onChapterEnd = { end ->
                        Assert.assertEquals(1_800_000L, end)
                        attempts++
                        live.value = live.value.copy(chapterEndPositionMs = 2_400_000L, chapterRemainingSeconds = 600L)
                        false
                    })
            }
        } } }
        compose.onNodeWithText("End of chapter").performClick().assertIsSelected()
        compose.onNodeWithText("Stop at end of chapter").performClick()
        compose.onNodeWithText("About 10 min left").assertIsDisplayed()
        compose.onNodeWithText("Chapter end changed. Try again or choose duration.").assertIsDisplayed()
        compose.onNodeWithText("Choose duration").assertIsDisplayed()
        compose.runOnIdle { Assert.assertEquals(1, attempts); Assert.assertEquals(0, durationStarts); Assert.assertFalse(dismissed) }
        compose.runOnIdle { live.value = live.value.copy(chapterEndPositionMs = null, chapterRemainingSeconds = null) }
        compose.onNodeWithText("End of chapter").assertIsSelected()
        compose.onNodeWithText("Chapter end unavailable").assertIsDisplayed()
        compose.onNodeWithText("Stop at end of chapter").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Sleep timer duration").assertDoesNotExist()
        DesignCapture.capture(compose, "review-sleep-chapter-unavailable-dark", hasText("Choose duration"),
            "Unavailable selected chapter remains explicit; no duration fallback or dismissal", ThemeMode.DARK,
            "listener-sleep-history", "full-screen")
        compose.onNodeWithText("Choose duration").performClick()
        compose.onNodeWithText("Duration").assertIsSelected()
        compose.onNodeWithText("30 min").assertIsDisplayed()
        compose.onNodeWithText("Start 30 min timer").performClick()
        compose.runOnIdle { Assert.assertEquals(1, durationStarts); Assert.assertTrue(dismissed) }
    }

    @Test fun runningLegacyDurationIsAnUnconfirmedChoiceUntilUpdate() {
        var accepted = 0
        val live = mutableStateOf(SleepState(remainingSeconds = 2_200, target = SleepTarget.Minutes(37)))
        compose.setContent { AppTheme(ThemeMode.DARK) {
            SleepSheet(live.value, 20, { accepted = it }, {}, {}, {}, {})
        } }
        compose.onNodeWithText("37 min").assertIsDisplayed()
        compose.onNodeWithText("Update to 37 min").assertIsDisplayed()
        compose.onNodeWithText("Snooze").assertIsDisplayed()
        compose.onNodeWithText("Cancel timer").assertIsDisplayed()
        compose.runOnIdle { live.value = live.value.copy(remainingSeconds = 2_199) }
        compose.onNodeWithText("37 min").assertIsDisplayed()
        compose.onNodeWithContentDescription("Sleep timer duration")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(7f) }
        compose.runOnIdle { Assert.assertEquals(0, accepted); Assert.assertEquals(SleepTarget.Minutes(37), live.value.target) }
        compose.onNodeWithText("Update to 50 min").performClick()
        compose.runOnIdle { Assert.assertEquals(50, accepted) }
    }

    @Test fun sleepChapterThemes() = themes("review-sleep-chapter", hasText("Stop at end of chapter")) {
        PlayerPanel(app, requireNotNull(connection), state, book, 30, {}, {})
        SleepSheet(fixtureSleep.copy(target = SleepTarget.ChapterEnd(1_800_000)), 30, {}, {}, {}, {}, {}, onChapterEnd = { true })
    }
    @Test fun sleepNthChapterSelectionUpdatesEstimateAndTarget() {
        var armedEnd: Long? = null
        var dismissed = false
        compose.setContent {
            AppTheme(ThemeMode.LIGHT) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        PlayerPanel(app, requireNotNull(connection), state, book, 30, {}, {})
                        SleepSheet(
                            multiChapterSleep,
                            30,
                            { error("Chapter selection must not start a duration timer") },
                            {}, {}, {},
                            { dismissed = true },
                            onChapterEnd = { end -> armedEnd = end; true },
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("End of chapter").performClick().assertIsSelected()
        compose.onNodeWithText("About 14 min left").assertIsDisplayed()
        compose.onNodeWithText("After Chapter 12: The Crossing").assertIsDisplayed()
        compose.onNodeWithText("Current chapter").assertIsDisplayed()
        compose.onNodeWithText("Next chapter · ~22 min").assertIsDisplayed()
        compose.onNodeWithText("Stop at end of chapter").assertIsDisplayed()
        compose.onNodeWithContentDescription("Fewer chapters").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Add another chapter").assertIsEnabled()

        compose.onNodeWithContentDescription("Add another chapter").performClick()
        compose.onNodeWithText("About 36 min left").assertIsDisplayed()
        compose.onNodeWithText("After Chapter 13: Night Watch").assertIsDisplayed()
        compose.onNodeWithText("2 chapters").assertIsDisplayed()
        compose.onNodeWithText("Next chapter · ~33 min").assertIsDisplayed()
        compose.onNodeWithText("Stop after 2 chapters").assertIsDisplayed()
        compose.onNodeWithContentDescription("Fewer chapters").assertIsEnabled()

        compose.onNodeWithContentDescription("Add another chapter").performClick()
        compose.onNodeWithText("About 1 h 9 min left").assertIsDisplayed()
        compose.onNodeWithText("After Chapter 14: The Return").assertIsDisplayed()
        compose.onNodeWithText("3 chapters").assertIsDisplayed()
        compose.onNodeWithText("Next chapter · ~25 min").assertIsDisplayed()
        compose.onNodeWithText("Stop after 3 chapters").assertIsDisplayed()

        compose.onNodeWithContentDescription("Fewer chapters").performClick()
        compose.onNodeWithText("About 36 min left").assertIsDisplayed()
        compose.onNodeWithText("After Chapter 13: Night Watch").assertIsDisplayed()
        compose.onNodeWithText("2 chapters").assertIsDisplayed()
        compose.onNodeWithText("Next chapter · ~33 min").assertIsDisplayed()
        compose.onNodeWithText("Stop after 2 chapters").performClick()
        compose.runOnIdle {
            Assert.assertEquals(3_120_000L, armedEnd)
            Assert.assertTrue(dismissed)
        }
    }
    @Test fun sleepNthChapterThemes() = themes("review-sleep-nth-chapter", hasText("Stop after 2 chapters")) {
        PlayerPanel(app, requireNotNull(connection), state, book, 30, {}, {})
        SleepSheet(
            multiChapterSleep.copy(target = SleepTarget.ChapterEnd(3_120_000L)),
            30, {}, {}, {}, {}, {}, onChapterEnd = { true },
        )
    }
    @Test fun sleepRunningThemes() = themes("review-sleep-running", hasText("Update to 50 min")) {
        PlayerPanel(app, requireNotNull(connection), state, book, 30, {}, {})
        SleepSheet(fixtureSleep.copy(remainingSeconds = 2_400, target = SleepTarget.Minutes(50), lastSession = null),
            20, {}, {}, {}, {}, {}, onChapterEnd = { true })
    }
    @Test fun aboutThemes() = themes("review-about", hasText("Check for updates")) {
        AboutHelpScreen()
    }
    @Test fun outputSheetThemes() = themes("review-output-sheet", hasText("Audio output"), beforeCapture = {
        compose.onNodeWithContentDescription("Choose audio output").performClick()
        val controllerField = PlaybackConnection::class.java.getDeclaredField("controller").apply { isAccessible = true }
        compose.waitUntil(15_000) { controllerField.get(connection) != null }
        compose.runOnIdle { requireNotNull(connection).refreshLocalOutputs() }
        compose.waitUntil(15_000) { requireNotNull(connection).localOutputs.value.devices.isNotEmpty() }
        val output = requireNotNull(connection).localOutputs.value.devices.first()
        compose.onNodeWithText(output.name).performClick()
        compose.waitUntil(5_000) { requireNotNull(connection).localOutputs.value.preferred == output.id }
        compose.onAllNodesWithText("Phone speaker").assertCountEquals(1)
        compose.onAllNodesWithText("Playing on · Phone speaker").assertCountEquals(0)
    }) { PlayerPanel(app, requireNotNull(connection), state, book, 30, {}, {}) }
    @Test fun equalizerThemes() = themes("review-equalizer", hasText("Remember EQ, balance and pitch per output")) {
        PlayerPanel(app, requireNotNull(connection), state, book, 30, {}, {})
        val sound by app.sound.state.collectAsState()
        EqualizerSheet(sound, app.sound, false, {})
    }
    @Test fun disconnectedLibbyThemes() = themes("review-libby-entry", hasText("Connect Libby")) {
        Scaffold(topBar = { TopAppBar(title = { Text("Libby") }) }) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                LibbyManagementScreen(app.libby, "Fixture library", onBrowse = {}, onLibrary = {}, onDownload = {}, onOpenLibbyApp = {}, onBack = {})
            }
        }
    }

}
