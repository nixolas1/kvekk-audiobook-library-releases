@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.mybooks.ui

import android.content.ComponentName
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.Modifier
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import app.mybooks.playback.ListeningHistory
import app.mybooks.playback.AudioService
import app.mybooks.playback.PlaybackState
import app.mybooks.playback.SleepTarget
import app.mybooks.playback.PlaybackConnection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Real generated audio and Media3, isolated from the listener's package and preferences. */
class PlayerSheetsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp

    private fun withPlayer(theme: ThemeMode, check: (MediaController) -> Unit) {
        assumeTrue("Run only in the isolated player QA app", (app.packageName.endsWith(".discoveryqa") || app.packageName == "app.mybooks.redesignqa"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val original = app.preferences.state.value
        val audio = File(app.cacheDir, "player-sheets-${UUID.randomUUID()}.wav")
        instrumentation.context.assets.open("playback-check.wav").use { input -> audio.outputStream().use { input.copyTo(it) } }
        val book = Book(title = "Player sheet check", author = "QA audio", tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), audio.name, 4000)))
        runBlocking { app.library.dao.save(book) }
        lateinit var connection: PlaybackConnection
        lateinit var future: com.google.common.util.concurrent.ListenableFuture<MediaController>
        compose.runOnUiThread {
            app.preferences.update(original.copy(autoSleep = false, shakeSnooze = false))
            app.sleep.cancel(); app.sleep.setSleepMode(false); app.sleep.setSpeed(1f)
            connection = PlaybackConnection(app)
            future = MediaController.Builder(app, SessionToken(app, ComponentName(app, AudioService::class.java))).buildAsync()
        }
        val controller = future.get(10, TimeUnit.SECONDS)
        try {
            compose.runOnUiThread { controller.repeatMode = Player.REPEAT_MODE_ALL; connection.play(book) }
            compose.setContent {
                val state by connection.stable.collectAsState()
                var sheetOpen by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(true) }
                AppTheme(theme) {
                    PlayerSheet(sheetOpen, { sheetOpen = false }, null) { motion, handle ->
                        PlayerPanel(app, connection, state, book, 20, { sheetOpen = false }, {},
                            sheetMotion = motion, dragHandle = handle)
                    }
                }
            }
            awaitPlayer(controller) { isPlaying && currentPosition > 100 }
            check(controller)
        } finally {
            compose.runOnUiThread {
                app.sleep.cancel(); app.sleep.setSleepMode(false); app.sleep.setSpeed(1f)
                controller.repeatMode = Player.REPEAT_MODE_OFF
                connection.stop(); connection.release(); MediaController.releaseFuture(future)
                app.preferences.update(original)
            }
            runBlocking { app.library.dao.removeBook(book) }
            audio.delete()
        }
    }

    private fun awaitPlayer(controller: MediaController, predicate: MediaController.() -> Boolean) {
        compose.waitUntil(10_000) { var ready = false; compose.runOnUiThread { ready = controller.predicate() }; ready }
    }

    private fun openSpeed() = compose.onNode(hasContentDescription("Playback speed,", substring = true)).performClick()
    private fun openSleep() = compose.onNode(hasContentDescription("Sleep timer,", substring = true)).performClick()
    private fun slider() = compose.onNodeWithContentDescription("Playback speed slider")

    private fun capture(name: String) {
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(400, 4_000)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.cacheDir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test fun playerToolsShowActiveAndInactiveDark() = capturePlayerToolStates(ThemeMode.DARK, "dark")

    @Test fun playerToolsShowActiveAndInactiveLight() = capturePlayerToolStates(ThemeMode.LIGHT, "light")

    private fun capturePlayerToolStates(theme: ThemeMode, suffix: String) = withPlayer(theme) { player ->
        val originalSound = app.sound.state.value
        try {
            compose.runOnUiThread {
                app.sound.reset()
                app.sleep.cancel()
                app.sleep.setSpeed(1f)
            }
            awaitPlayer(player) { abs(playbackParameters.speed - 1f) < .001f }
            listOf("Playback speed,", "Equalizer,", "Sleep timer,").forEach { description ->
                compose.onNode(hasContentDescription(description, substring = true))
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Inactive, Collapsed"))
            }
            capture("player-tools-inactive-$suffix.png")
            compose.runOnUiThread {
                app.sound.setEnabled(true)
                app.sound.setBand(0, 3f)
                app.sleep.setSpeed(1.35f)
                app.sleep.start(20)
            }
            awaitPlayer(player) { abs(playbackParameters.speed - 1.35f) < .001f }
            listOf("Playback speed,", "Equalizer,", "Sleep timer,").forEach { description ->
                compose.onNode(hasContentDescription(description, substring = true))
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Active, Collapsed"))
            }
            capture("player-tools-active-$suffix.png")
        } finally {
            compose.runOnUiThread { app.sound.restore(originalSound) }
        }
    }

    @Test fun draggingFullscreenSheetKeepsRealPlaybackRunning() = withPlayer(ThemeMode.DARK) { player ->
        compose.onNodeWithTag("player-toolbar").performTouchInput {
            swipe(center, center + Offset(0f, 650f), 900)
        }
        compose.waitForIdle()
        compose.onNodeWithTag("player-sheet").assertDoesNotExist()
        awaitPlayer(player) { isPlaying && currentPosition > 200 }
    }

    @Test fun animatedTransportKeepsPlaybackActionsImmediate() = withPlayer(ThemeMode.DARK) { player ->
        capture("animated-player-playing.png")
        compose.onNodeWithContentDescription("Pause").performClick()
        awaitPlayer(player) { !isPlaying }
        compose.onNodeWithContentDescription("Play").assertIsDisplayed()
        val rewind = compose.onNode(hasContentDescription("Back ", substring = true) and hasClickAction())
        compose.mainClock.autoAdvance = false
        repeat(3) { rewind.performClick() }
        compose.mainClock.advanceTimeBy(120)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.cacheDir, "animated-player-seeking.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        compose.mainClock.autoAdvance = true
        compose.runOnUiThread { assertFalse(player.isPlaying) }
        compose.onNodeWithContentDescription("Play").performClick()
        awaitPlayer(player) { isPlaying && currentPosition > 100 }
    }

    @Test fun miniPlayerLoadsBookCoverAndKeepsOpenAndPauseActions() {
        assumeTrue(app.packageName.endsWith(".discoveryqa") || app.packageName == "app.mybooks.redesignqa")
        val coverFile = File(app.cacheDir, "mini-cover.png")
        val coverColor = android.graphics.Color.rgb(20, 105, 140)
        val bitmap = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888).apply { eraseColor(coverColor) }
        coverFile.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        var opened = false
        var toggled = false
        try {
            val book = Book(title = "QA cover book", author = "QA", coverUrl = Uri.fromFile(coverFile).toString())
            compose.setContent {
                AppTheme(ThemeMode.DARK) {
                    MiniPlayer(PlaybackState(bookId = book.id, title = book.title, playing = true),
                        book, onClick = { opened = true }, onToggle = { toggled = true })
                }
            }
            val cover = compose.onNodeWithContentDescription("Current book cover", useUnmergedTree = true)
            compose.waitUntil(5_000) {
                val rendered = cover.captureToImage().asAndroidBitmap()
                rendered.getPixel(rendered.width / 2, rendered.height / 2) == coverColor
            }
            capture("mini-player-dark.png")
            compose.onNodeWithContentDescription("Pause").performClick()
            compose.runOnIdle { assertTrue(toggled); assertFalse(opened) }
            compose.onNodeWithText("QA cover book").performClick()
            compose.runOnIdle { assertTrue(opened) }
        } finally { coverFile.delete() }
    }

    @Test fun playerSettingsOpensPreferencesAndTimeDisplayWithoutStoppingPlayback() = withPlayer(ThemeMode.DARK) { player ->
        compose.onNodeWithContentDescription("Full book progress").assertIsDisplayed()
        capture("player-cover-dark.png")
        compose.onNodeWithContentDescription("More player options").performClick()
        compose.onNodeWithText("Player settings").performClick()
        compose.onNodeWithContentDescription("Start at night").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Shake or turn to snooze").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(app.preferences.state.value.shakeSnooze) }
        capture("player-settings-dark.png")
        compose.onNodeWithText("Time display").performScrollTo().performClick()
        compose.onNodeWithText("Use listening time").performScrollTo()
        // ToggleRow's switch owns the action, so check via its content description.
        compose.onNodeWithContentDescription("Use listening time").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(app.preferences.state.value.remainingAtPlaybackSpeed); assertTrue(player.isPlaying) }
    }

    @Test fun speedSliderAndPresetsChangeRealPlaybackInASheet() = withPlayer(ThemeMode.LIGHT) { player ->
        openSpeed()
        slider().assertIsDisplayed().assertIsEnabled()
        slider().performSemanticsAction(SemanticsActions.SetProgress) { it(1.35f) }
        awaitPlayer(player) { abs(playbackParameters.speed - 1.35f) < .001f && isPlaying }
        slider().performTouchInput {
            swipe(Offset(width * .34f, centerY), Offset(width * .7f, centerY), durationMillis = 500)
        }
        awaitPlayer(player) { playbackParameters.speed > 1.35f && playbackParameters.speed <= 2f && isPlaying }
        compose.onNodeWithText("1.5×").performClick()
        awaitPlayer(player) { abs(playbackParameters.speed - 1.5f) < .001f }
        slider().performSemanticsAction(SemanticsActions.SetProgress) { it(.5f) }
        awaitPlayer(player) { abs(playbackParameters.speed - .5f) < .001f }
        slider().performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        awaitPlayer(player) { abs(playbackParameters.speed - 2f) < .001f }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription("Playback speed slider") and
                SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "2.00×")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("0.85×").performClick()
        awaitPlayer(player) { abs(playbackParameters.speed - .85f) < .001f }
        compose.onNodeWithContentDescription("Close playback speed").performClick()
        openSpeed()
        slider().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "0.85×"))
        compose.onNodeWithContentDescription("Increase speed by 0.05").performClick()
        awaitPlayer(player) { abs(playbackParameters.speed - .9f) < .001f }
        compose.onNodeWithContentDescription("Decrease speed by 0.05").performClick()
        awaitPlayer(player) { abs(playbackParameters.speed - .85f) < .001f }
        compose.onNodeWithText("Reset to 1×").performClick()
        awaitPlayer(player) { abs(playbackParameters.speed - 1f) < .001f }
        slider().performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        awaitPlayer(player) { abs(playbackParameters.speed - 2f) < .001f }
        capture("speed-sheet-light.png")
        compose.onNodeWithContentDescription("Close playback speed").performClick()
        slider().assertDoesNotExist()
        compose.onNodeWithContentDescription("Close player").assertIsDisplayed()
        openSpeed()
        slider().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "2.00×"))
        compose.onNodeWithContentDescription("Close playback speed").performClick()
        compose.runOnIdle { assertNull(player.playerError) }
    }

    @Test fun sleepSheetKeepsTimerControlsAndHandsOffFromSpeed() = withPlayer(ThemeMode.DARK) { player ->
        openSpeed()
        slider().performSemanticsAction(SemanticsActions.SetProgress) { it(1.35f) }
        awaitPlayer(player) { abs(playbackParameters.speed - 1.35f) < .001f }
        compose.onNodeWithContentDescription("Close playback speed").performClick()
        openSleep()
        // Timer duration is chosen with the slider only; there are no preset chips.
        compose.onNodeWithContentDescription("Sleep timer duration").assertIsDisplayed()
        compose.onNodeWithText("20 min").assertIsDisplayed()
        compose.onAllNodes(hasText("20 min") and hasClickAction()).assertCountEquals(0)
        compose.onNodeWithText("15 min").assertDoesNotExist()
        compose.onNodeWithContentDescription("Edit Sleep mode EQ").performClick()
        compose.onNodeWithContentDescription("Sleep mode speed")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(.8f) }
        compose.onNodeWithContentDescription("Sleep mode pitch")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(.9f) }
        compose.runOnIdle {
            assertEquals(.8f, app.preferences.state.value.sleepSpeed, .001f)
            assertEquals(.9f, app.preferences.state.value.sleepPitch, .001f)
            assertEquals(1.35f, player.playbackParameters.speed, .001f)
        }
        compose.onNodeWithContentDescription("Close Sleep mode EQ").performClick()
        compose.onNodeWithText("Speed 0.80× · Pitch 0.90×").assertIsDisplayed()
        // Sleep mode is only a choice until a timer runs: it must not change the pace on its own.
        compose.onNodeWithContentDescription("Enable Sleep mode EQ").performClick()
        compose.runOnIdle { assertTrue(app.sleep.state.value.sleepMode); assertFalse(app.sleep.state.value.sleepActive) }
        compose.onNodeWithContentDescription("Enable Sleep mode EQ").performClick()
        compose.runOnIdle { assertFalse(app.sleep.state.value.sleepMode) }
        compose.onNodeWithText("Start 20 min timer").performClick()
        compose.waitUntil { app.sleep.state.value.remainingSeconds?.let { it in 1190L..1200L } == true }
        compose.onNodeWithContentDescription("Sleep timer duration").assertDoesNotExist()
        compose.onNode(hasContentDescription("Sleep timer,", substring = true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Active, Collapsed"))
        openSleep()
        compose.onNodeWithText("Cancel timer").assertIsDisplayed()
        // Discrete slider index 7 selects 50 minutes (the slider does not expose minutes directly).
        compose.onNodeWithContentDescription("Sleep timer duration").performSemanticsAction(SemanticsActions.SetProgress) { it(7f) }
        // Selecting a duration must not restart a running timer before Update is pressed.
        compose.runOnIdle { assertTrue(app.sleep.state.value.remainingSeconds!! <= 1200L) }
        compose.onNodeWithText("Update to 50 min").performClick()
        compose.waitUntil { app.sleep.state.value.remainingSeconds?.let { it in 2990L..3000L } == true }
        compose.onNodeWithContentDescription("Sleep timer duration").assertDoesNotExist()
        openSleep()
        compose.onNodeWithText("50 min").assertIsDisplayed()
        compose.onNodeWithText("Update to 50 min").assertIsDisplayed()
        compose.onNodeWithContentDescription("Sleep timer duration").performSemanticsAction(SemanticsActions.SetProgress) { it(6f) }
        compose.onNodeWithText("Update to 40 min").assertIsDisplayed()
        compose.onNodeWithContentDescription("Edit Sleep mode EQ").performClick()
        compose.onNodeWithContentDescription("Close Sleep mode EQ").performClick()
        compose.onNodeWithText("Update to 40 min").assertIsDisplayed()
        compose.runOnIdle { assertEquals(SleepTarget.Minutes(50), app.sleep.state.value.target) }
        compose.onNodeWithContentDescription("Enable Sleep mode EQ").performClick()
        awaitPlayer(player) { abs(playbackParameters.speed - app.preferences.state.value.sleepSpeed) < .001f }
        capture("sleep-sheet-dark.png")
        compose.onNodeWithContentDescription("Close sleep settings").performClick()
        compose.onNodeWithContentDescription("Close player").assertIsDisplayed()
        openSpeed()
        slider().assertIsNotEnabled()
        compose.onNodeWithText("1.5×").assertIsNotEnabled()
        compose.onNodeWithText("Open sleep settings").performClick()
        slider().assertDoesNotExist()
        compose.onNodeWithContentDescription("Enable Sleep mode EQ").assertIsOn().performClick()
        awaitPlayer(player) { abs(playbackParameters.speed - 1.35f) < .001f }
        compose.onNodeWithText("Snooze").performClick()
        compose.waitUntil { app.sleep.state.value.remainingSeconds?.let { it in 2990L..3000L } == true }
        compose.onNodeWithText("Cancel timer").performClick()
        compose.waitUntil { app.sleep.state.value.remainingSeconds == null }
        compose.onNodeWithText("Duration").assertIsSelected()
        compose.onNodeWithContentDescription("Close sleep settings").performClick()
        compose.onNodeWithContentDescription("Close player").assertIsDisplayed()
        compose.runOnIdle { assertTrue(player.isPlaying); assertNull(player.playerError) }
    }

    @Test fun timerStartAndExpiryRecordHistoryAndPauseRealPlayback() = withPlayer(ThemeMode.DARK) { player ->
        var bookId = ""
        compose.runOnUiThread { bookId = player.currentMediaItem!!.mediaId.substringBefore('/') }
        val history = ListeningHistory.get(app)
        openSleep()
        compose.onNodeWithText("Start 20 min timer").performClick()
        compose.waitUntil(5_000) {
            history.events.value.any { it.bookId == bookId && it.action == "Sleep timer started · 20m" }
        }
        // Advance only this isolated fixture's deadline, then use the production expiry path.
        compose.runOnUiThread {
            app.sleep.javaClass.getDeclaredField("deadline").apply { isAccessible = true }
                .set(app.sleep, android.os.SystemClock.elapsedRealtime() - 1L)
            app.sleep.tick()
        }
        awaitPlayer(player) { !isPlaying && !playWhenReady }
        compose.waitUntil(5_000) {
            history.events.value.any { it.bookId == bookId && it.action == "Stopped by sleep timer" }
        }
        openSleep()
        compose.onNodeWithText("Sleep timer finished").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close sleep settings").performClick()
        compose.onNodeWithContentDescription("Play").performClick()
        awaitPlayer(player) { isPlaying }
        compose.onNodeWithContentDescription("Pause").performClick()
        awaitPlayer(player) { !isPlaying }
        compose.waitUntil(5_000) {
            history.events.value.lastOrNull { it.bookId == bookId }?.action == "Paused"
        }
        compose.runOnIdle {
            assertEquals(1, history.events.value.count { it.bookId == bookId && it.action == "Stopped by sleep timer" })
            assertNull(player.playerError)
        }
    }

}
