package app.mybooks

import android.content.Intent
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.activity.enableEdgeToEdge
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.*
import app.mybooks.playback.*
import app.mybooks.ui.MyAudiobooks
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File

class StartupPlaybackUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val players = mutableListOf<PlaybackConnection>()
    private lateinit var audio: File
    private lateinit var artwork: File
    private lateinit var originalPreferences: ListeningSettings

    @Before fun setup() {
        assumeTrue(app.packageName in setOf("app.mybooks.startupqa", "app.mybooks.hardeningqa", "app.mybooks.redesignqa", "app.mybooks.coverfeedback.discoveryqa", "app.mybooks.seekrestore.discoveryqa"))
        originalPreferences = app.preferences.state.value
        app.preferences.update(originalPreferences.copy(theme = ThemeMode.LIGHT, autoSleep = false,
            nighttimeBlackTheme = false, hideNowPlayingMetadata = false))
        runBlocking { app.library.dao.allBooks().forEach { app.library.dao.removeBook(it) } }
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        artwork = File(app.cacheDir, "startup-square-cover.png")
        val bitmap = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(34, 67, 78))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(239, 203, 133); textSize = 52f }
        canvas.drawCircle(240f, 185f, 110f, paint)
        paint.color = Color.WHITE
        canvas.drawText("STARTUP", 115f, 375f, paint)
        artwork.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        audio = File(app.cacheDir, "startup.wav")
        InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input -> audio.outputStream().use(input::copyTo) }
    }
    @After fun cleanup() {
        if (app.packageName !in setOf("app.mybooks.startupqa", "app.mybooks.hardeningqa", "app.mybooks.redesignqa", "app.mybooks.coverfeedback.discoveryqa", "app.mybooks.seekrestore.discoveryqa")) return
        compose.runOnUiThread { players.forEach { it.stop(); it.release() } }
        app.stopService(Intent(app, AudioService::class.java))
        runBlocking { app.library.dao.allBooks().forEach { app.library.dao.removeBook(it) } }
        audio.delete()
        artwork.delete()
        app.preferences.update(originalPreferences)
    }
    private fun book(id: String, played: Long, finished: Boolean = false) = Book(id = id, title = "Startup $id", author = "Fixture author", coverUrl = Uri.fromFile(artwork).toString(), lastPlayedAt = played,
        finished = finished, tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), "One", 4000), AudioTrack(Uri.fromFile(audio).toString(), "Two", 4000)),
        trackIndex = 1, positionMs = 800)
    private fun save(vararg books: Book) = runBlocking { books.forEach { app.library.dao.save(it) } }
    /** An unfinished restored book opens Now Playing at launch; tests that look at the Library close it first. */
    private fun closeRestoredPlayer() {
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Close player").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Close player").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Close player").fetchSemanticsNodes().isEmpty() }
    }
    private fun screenshot(name: String) {
        compose.waitForIdle()
        val bitmap = if (name.startsWith("audio-cover-play-feedback")) {
            compose.onRoot().captureToImage().asAndroidBitmap()
        } else InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.getExternalFilesDir(null), name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    private fun awaitFullScreen(player: PlaybackConnection) {
        compose.waitUntil(10_000) {
            player.startupRestorationComplete.value &&
                compose.onAllNodesWithContentDescription("Close player").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText("Library").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText("Library").assertDoesNotExist()
        compose.onNodeWithContentDescription("Current book cover").assertDoesNotExist()
        assertFalse(player.state.value.playing)
    }
    private fun maximizeMiniPlayer() {
        compose.onNode(hasClickAction() and hasAnyDescendant(hasContentDescription("Current book cover")), useUnmergedTree = true).performClick()
    }
    private fun connect(): PlaybackConnection {
        lateinit var result: PlaybackConnection
        compose.runOnUiThread { result = PlaybackConnection(app); players += result }
        return result
    }

    @Test fun libraryStartsWithPausedLastListenAndPlayResumesIt() {
        val latest = book("latest", 20)
        save(book("older", 10), latest)
        val player = connect()
        compose.setContent { MyAudiobooks(app, player) }
        compose.waitUntil(10_000) { player.state.value.bookId == latest.id }
        // Opening the app shows Now Playing for the unfinished book, still paused.
        awaitFullScreen(player)
        screenshot("now-playing-safe-area.png")
        closeRestoredPlayer()
        compose.onNode(hasClickAction() and hasText("Library")).assertIsSelected()
        compose.onNodeWithContentDescription("Current book cover").assertIsDisplayed()
        compose.onNodeWithTag("mini-player-caption", useUnmergedTree = true)
            .assertTextEquals("Under 1 min left").assertIsDisplayed()
        screenshot("now-playing-light-mini.png")
        maximizeMiniPlayer()
        awaitFullScreen(player)
        screenshot("now-playing-light-full.png")
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Close player").fetchSemanticsNodes().isEmpty() }
        compose.onNode(hasClickAction() and hasText("Library")).assertIsSelected()
        compose.onNodeWithContentDescription("Current book cover").assertIsDisplayed()
        assertEquals(1, player.state.value.trackIndex)
        assertEquals(800L, player.state.value.positionMs)
        Thread.sleep(700) // Real Media3 time: restoration must stay paused and leave history untouched.
        assertFalse(player.state.value.playing)
        assertEquals(latest, runBlocking { app.library.dao.book(latest.id) })
        compose.onNodeWithContentDescription("Play").performClick()
        compose.waitUntil(10_000) { player.state.value.playing && player.state.value.positionMs > 1100 }
        assertEquals(1, player.state.value.trackIndex)
        compose.onNodeWithContentDescription("Pause").performClick()
    }

    @Test fun coverTapAndAppSeekingKeepNotificationTimelineReadOnly() {
        val latest = book("cover-controls", 20).copy(trackIndex = 0, positionMs = 900,
            tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), "One", 4000)))
        save(latest)
        val player = connect()
        compose.setContent { MyAudiobooks(app, player) }
        awaitFullScreen(player)
        screenshot("audio-player-parchment")
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Play from cover").performClick()
        compose.mainClock.advanceTimeBy(60)
        screenshot("audio-cover-play-feedback-entering")
        compose.mainClock.advanceTimeBy(120)
        screenshot("audio-cover-play-feedback")
        compose.mainClock.advanceTimeBy(300)
        screenshot("audio-cover-play-feedback-exiting")
        compose.mainClock.advanceTimeBy(220)
        screenshot("audio-cover-play-feedback-settled")
        compose.mainClock.autoAdvance = true
        compose.waitUntil(10_000) { player.state.value.playing && player.position.value > 1100 }
        compose.onNodeWithContentDescription("Pause from cover").performClick()
        compose.waitUntil(10_000) { !player.state.value.playing }
        val progress = compose.onNode(hasContentDescription("Playback position") or hasContentDescription("Chapter progress"))
        progress.assertIsEnabled().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(2_000f) }
        compose.waitUntil(10_000) { player.state.value.positionMs in 1_900..2_100 }
        compose.runOnIdle { assertFalse(player.state.value.playing) }
        // The whole-book strip inside the artwork stays read-only.
        compose.onNodeWithContentDescription("Full book progress")
            .assert(SemanticsMatcher.keyNotDefined(androidx.compose.ui.semantics.SemanticsActions.SetProgress))
        compose.onNodeWithContentDescription("Play from cover").performClick()
        compose.waitUntil(10_000) { player.state.value.playing }
        progress.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(500f) }
        compose.waitUntil(10_000) { player.state.value.playing && player.state.value.positionMs in 400..1_400 }
        // Touch dragging works too, without changing whether playback is running.
        progress.performTouchInput {
            swipe(androidx.compose.ui.geometry.Offset(width * .25f, centerY),
                androidx.compose.ui.geometry.Offset(width * .6f, centerY), 120)
        }
        compose.waitUntil(10_000) { player.state.value.playing && player.state.value.positionMs > 2_000 }
        compose.onNodeWithContentDescription("Pause from cover").performClick()
        compose.waitUntil(10_000) { !player.state.value.playing }
        val paused = player.state.value.positionMs
        screenshot("audio-player-paused")
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.executeShellCommand("cmd statusbar expand-notifications").close()
        Thread.sleep(500) // Platform notification shade has its own compositor outside Compose.
        screenshot("audio-media-card")
        fun findProgress(node: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.viewIdResourceName?.contains("media_progress") == true || node.className?.toString() == "android.widget.SeekBar") return node
            for (index in 0 until node.childCount) findProgress(node.getChild(index))?.let { return it }
            return null
        }
        val cardProgress = findProgress(automation.rootInActiveWindow)
        assertNotNull("System media card must expose its progress view for drag verification", cardProgress)
        if (cardProgress != null) {
            assertFalse(cardProgress.actionList.any { it.id == android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id })
            val bounds = android.graphics.Rect(); cardProgress.getBoundsInScreen(bounds)
            val start = android.os.SystemClock.uptimeMillis()
            for (index in 0..10) {
                val action = when (index) { 0 -> android.view.MotionEvent.ACTION_DOWN; 10 -> android.view.MotionEvent.ACTION_UP; else -> android.view.MotionEvent.ACTION_MOVE }
                val event = android.view.MotionEvent.obtain(start, start + index * 20L, action,
                    bounds.left + bounds.width() * index / 10f, bounds.exactCenterY(), 0)
                automation.injectInputEvent(event, true); event.recycle()
            }
            compose.runOnIdle { assertEquals(paused, player.state.value.positionMs) }
        }
        automation.executeShellCommand("cmd statusbar collapse").close()
        for (theme in listOf(ThemeMode.DARK, ThemeMode.BLACK)) {
            app.preferences.update(app.preferences.state.value.copy(theme = theme))
            screenshot("audio-player-${theme.name.lowercase()}")
        }
    }

    @Test fun backgroundPlaybackContinuesWithoutUiTicksAndRefreshesOnResume() {
        val latest = book("efficiency", 20).copy(trackIndex = 0, positionMs = 0,
            tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), "One", 4000)))
        save(latest)
        val player = connect()
        val observer = connect()
        compose.runOnUiThread { player.play(latest) }
        compose.waitUntil(10_000) { player.state.value.playing && observer.state.value.playing && player.position.value > 100 }
        compose.runOnUiThread { player.setUiActive(false) }
        val frozen = player.position.value
        val serviceStart = observer.position.value
        Thread.sleep(1200)
        assertEquals("Inactive UI should not tick", frozen, player.position.value)
        assertTrue("Real Media3 playback must continue", observer.position.value >= serviceStart + 800)
        compose.runOnUiThread { player.setUiActive(true) }
        assertTrue("Foreground immediately catches up: frozen=$frozen resumed=${player.position.value} state=${player.state.value}",
            player.position.value >= frozen + 800)
        compose.runOnUiThread { player.pause() }
        compose.waitUntil(5000) { !player.state.value.playing }
        val paused = player.position.value
        Thread.sleep(700)
        assertEquals(paused, player.position.value)
        compose.runOnUiThread { player.seek(500) }
        compose.waitUntil(5000) { player.position.value in 450..550 }
    }

    @Test fun artworkBlockStaysCenteredAtNormalText() = verifyCenteredArtwork(1f)

    @Test fun hiddenMetadataKeepsSquareArtworkSizeAtEnlargedText() = verifyCenteredArtwork(1.3f)

    private fun verifyCenteredArtwork(fontScale: Float) {
        val latest = book("artwork", 20)
        save(latest)
        val player = connect()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                MyAudiobooks(app, player)
            }
        }
        awaitFullScreen(player)
        val cover = compose.onNodeWithContentDescription("${latest.title} cover")
        compose.waitUntil(10_000) {
            val bounds = cover.fetchSemanticsNode().boundsInRoot
            kotlin.math.abs(bounds.width - bounds.height) < 2f
        }
        compose.onNodeWithText("Fixture author").assertIsDisplayed()
        val initialHeight = cover.fetchSemanticsNode().boundsInRoot.height
        val initialTitleCount = compose.onAllNodesWithText(latest.title).fetchSemanticsNodes().size
        val tools = compose.onNodeWithContentDescription("Playback speed", substring = true)
        tools.assertIsDisplayed()
        val toolBottom = tools.fetchSemanticsNode().boundsInRoot.bottom
        val rootBottom = compose.onRoot().fetchSemanticsNode().boundsInRoot.bottom
        val density = compose.activity.resources.displayMetrics.density
        assertTrue("Tools stay near the bottom safe area", rootBottom - toolBottom < 80 * density)
        fun assertCentered() {
            val toolbarBottom = compose.onNodeWithTag("player-toolbar").fetchSemanticsNode().boundsInRoot.bottom
            val block = compose.onNodeWithTag("player-artwork-block").fetchSemanticsNode().boundsInRoot
            val chapterTop = compose.onNodeWithTag("player-playback-controls").fetchSemanticsNode().boundsInRoot.top
            assertEquals("Artwork plus visible metadata has equal breathing room", block.top - toolbarBottom, chapterTop - block.bottom, 3f)
        }
        assertCentered()
        screenshot("now-playing-centered-normal-font-$fontScale.png")
        compose.runOnUiThread { app.preferences.update(app.preferences.state.value.copy(hideNowPlayingMetadata = true)) }
        compose.onNodeWithText("Fixture author").assertDoesNotExist()
        val hiddenHeight = cover.fetchSemanticsNode().boundsInRoot.height
        println("Artwork height px: metadata visible=$initialHeight hidden=$hiddenHeight")
        assertEquals("Metadata visibility preserves artwork height", initialHeight, hiddenHeight, 2f)
        compose.onNodeWithText("Fixture author").assertDoesNotExist()
        // The artwork fallback retains its own title semantics behind the loaded image.
        compose.onAllNodesWithText(latest.title).assertCountEquals(initialTitleCount - 1)
        compose.onNodeWithContentDescription("Play").assertIsDisplayed()
        assertEquals(toolBottom, tools.fetchSemanticsNode().boundsInRoot.bottom, 2f)
        assertCentered()
        screenshot("now-playing-centered-hidden-metadata-font-$fontScale.png")
        assertFalse(player.state.value.playing)
    }

    @Test fun compactPlayerKeepsBottomToolsReachable() {
        save(book("compact", 20))
        val player = connect()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.3f)) {
                Box(Modifier.height(400.dp)) { MyAudiobooks(app, player) }
            }
        }
        awaitFullScreen(player)
        for (hideMetadata in listOf(false, true)) {
            compose.runOnUiThread { app.preferences.update(app.preferences.state.value.copy(hideNowPlayingMetadata = hideMetadata)) }
            compose.onNodeWithContentDescription("Playback speed", substring = true).performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("Sleep timer", substring = true).assertIsDisplayed()
            compose.onNodeWithContentDescription("Equalizer", substring = true).assertIsDisplayed()
            screenshot("now-playing-compact-${if (hideMetadata) "big" else "normal"}.png")
            compose.onNodeWithContentDescription("Close player").performScrollTo().assertIsDisplayed()
        }
        assertFalse(player.state.value.playing)
    }

    @Test fun finishedLastListenLeavesMiniPlayerHidden() {
        save(book("older", 10), book("latest", 20, finished = true))
        val player = connect()
        compose.setContent { MyAudiobooks(app, player) }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("2 books").fetchSemanticsNodes().isNotEmpty() }
        Thread.sleep(1000)
        assertNull(player.state.value.bookId)
        compose.onNodeWithContentDescription("Current book cover").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close player").assertDoesNotExist()
        compose.onNode(hasClickAction() and hasText("Library")).assertIsSelected()
    }

    @Test fun explicitPlayWinsOverStartupRestore() {
        val chosen = book("chosen", 0)
        save(book("latest", 20), chosen)
        lateinit var player: PlaybackConnection
        compose.runOnUiThread { player = PlaybackConnection(app); players += player; player.play(chosen) }
        compose.waitUntil(10_000) { player.state.value.playing && player.state.value.positionMs > 1000 }
        assertEquals(chosen.id, player.state.value.bookId)
    }

    @Test fun reconnectKeepsTheAlreadyPlayingBook() {
        val active = book("active", 0)
        save(book("latest", 20), active)
        val first = connect()
        compose.runOnUiThread { first.play(active) }
        compose.waitUntil(10_000) { first.state.value.playing }
        val second = connect()
        compose.waitUntil(10_000) { second.state.value.playing }
        assertEquals(active.id, second.state.value.bookId)
    }

    @Test fun reconnectClearsAPausedBookMarkedFinished() {
        val latest = book("latest", 20)
        save(book("older", 10), latest)
        val first = connect()
        compose.waitUntil(10_000) { first.state.value.bookId == latest.id }
        runBlocking { app.library.dao.finish(latest.id, true) }
        val second = connect()
        compose.setContent { MyAudiobooks(app, second) }
        compose.waitUntil(10_000) { first.state.value.bookId == null }
        assertNull(second.state.value.bookId)
        compose.onNodeWithContentDescription("Current book cover").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close player").assertDoesNotExist()
    }
}
