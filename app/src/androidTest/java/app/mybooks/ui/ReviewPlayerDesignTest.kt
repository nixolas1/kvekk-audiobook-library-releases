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
    private val state = PlaybackState(bookId = book.id, title = book.title, trackName = "Chapter 12", positionMs = 960_000, durationMs = 1_800_000, trackIndex = 0, chapters = listOf(AudioChapter("Chapter 12", 0, 0, 1_800_000)), currentChapterIndex = 0, seekable = true)
    @Before fun setup() {
        check(app.packageName == "app.mybooks.redesignqa")
        compose.runOnUiThread { compose.activity.enableEdgeToEdge(); connection = PlaybackConnection(app, initialUiActive = false) }
        @Suppress("UNCHECKED_CAST")
        val playbackFlow = PlaybackConnection::class.java.getDeclaredField("mutable").apply { isAccessible = true }.get(connection) as MutableStateFlow<PlaybackState>
        @Suppress("UNCHECKED_CAST")
        val sleepFlow = SleepController::class.java.getDeclaredField("mutable").apply { isAccessible = true }.get(app.sleep) as MutableStateFlow<SleepState>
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
    @Test fun sleepSheetThemes() = themes("review-sleep-sheet", hasText("Stop playing after")) {
        PlayerPanel(app, requireNotNull(connection), state, book, 30, {}, {})
        SleepSheet(fixtureSleep, 30, {}, {}, {}, {}, {}, onChapterEnd = {}, onReturnToStart = {})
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
    @Test fun disconnectedLibbyThemes() = themes("review-libby-entry", hasText("Setup code from Libby")) {
        Scaffold(topBar = { TopAppBar(title = { Text("Libby") }) }) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                LibbyManagementScreen(app.libby, "Fixture library", onBrowse = {}, onLibrary = {}, onDownload = {}, onOpenLibbyApp = {}, onBack = {})
            }
        }
    }

}
