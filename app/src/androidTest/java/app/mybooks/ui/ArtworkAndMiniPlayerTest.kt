package app.mybooks.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import app.mybooks.playback.PlaybackState
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/** Uses decoded local PNGs so artwork shape checks exercise Coil and the actual layout. */
class ArtworkAndMiniPlayerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp

    private fun png(width: Int, height: Int, color: Int): File {
        val file = File(app.cacheDir, "artwork-${UUID.randomUUID()}.png")
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return file
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.getExternalFilesDir(null), name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun coverRatio(width: Int, height: Int, expected: Float, color: Int, screenshotName: String) {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val file = png(width, height, color)
        try {
            val title = "Local ${width}x$height edition"
            compose.setContent {
                AppTheme(ThemeMode.DARK) {
                    NaturalCover(title, Uri.fromFile(file).toString(), Modifier.width(180.dp).height(200.dp))
                }
            }
            val cover = compose.onNodeWithContentDescription("$title cover")
            compose.waitUntil(5_000) {
                val rendered = cover.captureToImage().asAndroidBitmap()
                rendered.getPixel(rendered.width / 2, rendered.height / 2) == color
            }
            compose.waitForIdle()
            val bounds = cover.fetchSemanticsNode().boundsInRoot
            assertTrue("Decoded cover should have measurable dimensions", bounds.width > 0 && bounds.height > 0)
            assertEquals("Rendered artwork ratio", expected.toDouble(), (bounds.width / bounds.height).toDouble(), 0.03)
            screenshot(screenshotName)
        } finally { file.delete() }
    }

    @Test fun squarePngRendersSquare() = coverRatio(200, 200, 1f,
        android.graphics.Color.rgb(25, 95, 140), "natural-cover-square.png")

    @Test fun portraitPngKeepsThreeQuarterRatio() = coverRatio(150, 200, .75f,
        android.graphics.Color.rgb(140, 70, 35), "natural-cover-portrait.png")

    @Test fun pausedMiniPlayerHasSeparateRewindAndPlayTargets() {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        var rewinds = 0
        var plays = 0
        var playing by mutableStateOf(false)
        var opens = 0
        val book = Book(title = "The Maelstrom | Chapter 112: Garet and the Long Journey Home", author = "QA")
        compose.setContent {
            AppTheme(ThemeMode.DARK) {
                MiniPlayer(PlaybackState(bookId = book.id, title = book.title, playing = playing, trackIndex = 0, durationMs = 600_000, positionMs = 120_000), book,
                    onClick = { opens++ }, onToggle = { plays++; playing = !playing }, onRewind = { rewinds++ })
            }
        }
        compose.onNodeWithText("8 min left").assertIsDisplayed()
        val rewind = compose.onNode(hasContentDescription("Rewind", substring = true) and hasClickAction())
        val play = compose.onNode(hasContentDescription("Play") and hasClickAction())
        val rewindBounds = rewind.fetchSemanticsNode().boundsInRoot
        val playBounds = play.fetchSemanticsNode().boundsInRoot
        val gapDp = (playBounds.left - rewindBounds.right) / app.resources.displayMetrics.density
        assertTrue("Rewind and Play targets need at least 12dp separation; got $gapDp", gapDp >= 12f - 0.5f)
        val preview = compose.onNode(hasText("8 min left") and hasClickAction()).captureToImage().asAndroidBitmap()
        File(app.getExternalFilesDir(null), "mini-player-paused-controls.png").outputStream().use {
            preview.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        rewind.performClick()
        compose.runOnIdle { assertEquals(1, rewinds); assertEquals(0, plays); assertEquals(0, opens) }
        compose.mainClock.autoAdvance = false
        play.performClick()
        for (frame in 0..3) {
            compose.mainClock.advanceTimeBy(80)
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            File(app.cacheDir, "mini-motion-$frame.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        compose.onNodeWithContentDescription("Pause").assertHasClickAction()
        repeat(3) { rewind.performClick() }
        compose.runOnIdle { assertEquals(4, rewinds); assertEquals(1, plays); assertEquals(0, opens) }
        compose.mainClock.autoAdvance = true
        compose.onNode(hasText(book.title) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(1, opens) }
        compose.runOnIdle { assertEquals(4, rewinds); assertEquals(1, plays); assertEquals(1, opens) }
    }
}
