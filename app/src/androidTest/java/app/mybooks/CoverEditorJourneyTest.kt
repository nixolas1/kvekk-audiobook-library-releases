package app.mybooks

import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.ui.PlayerCoverCutoutDialog
import app.mybooks.ui.PlayerCoverCutouts
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Uses production editor controls and actual packaged GrabCut, then inspects the saved PNG. */
class CoverEditorJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp

    @Test fun allSystemsRedManualRefinementUndoAndReedit() = manualJourney("cover-3.jpg")
    @Test fun hailMaryManualRefinementUndoAndReedit() = manualJourney("pick-5.jpg")

    private fun manualJourney(asset: String) {
        assumeTrue(app.packageName == "app.mybooks.coverqa")
        val source = File(app.cacheDir, "editor-$asset")
        InstrumentationRegistry.getInstrumentation().context.assets.open("website-fixtures/$asset").use { input -> source.outputStream().use(input::copyTo) }
        val originalBytes = source.readBytes()
        val uri = Uri.fromFile(source).toString()
        val id = "editor-journey-$asset"
        val store = PlayerCoverCutouts(app)
        var open by mutableStateOf(true)
        var initialPath by mutableStateOf<String?>(null)
        var applied: String? = null
        compose.setContent {
            DesignComponent(ThemeMode.LIGHT) {
                if (open) PlayerCoverCutoutDialog(id, uri, store,
                    onApplied = { applied = it; open = false }, onDismiss = { open = false }, initialPath = initialPath)
            }
        }
        fun awaitEditor() {
            compose.waitUntil(15_000) { runCatching { compose.onNodeWithTag("cutout_editor_canvas").assertIsDisplayed() }.isSuccess }
        }
        fun action(name: String) {
            try { compose.onNodeWithTag(name).assertIsDisplayed().performClick() }
            catch (failure: Throwable) {
                val output = File(app.getExternalFilesDir(null), "editor-failure-$asset-$name")
                File(output.path + ".txt").writeText(compose.onRoot(useUnmergedTree = true).printToString())
                val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                File(output.path + ".png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                image.recycle()
                throw failure
            }
        }
        fun touchUp() {
            if (compose.onAllNodesWithTag("cutout_tool_keep").fetchSemanticsNodes().isEmpty()) action("cutout_touch_up")
        }
        fun centerMark() = compose.onNodeWithTag("cutout_editor_canvas").performTouchInput { click(center) }
        fun apply(): String {
            applied = null
            action("cutout_apply")
            compose.waitUntil(10_000) { applied != null }
            return requireNotNull(applied)
        }
        fun reopen(path: String) {
            compose.runOnIdle { initialPath = path; open = true }
            awaitEditor()
        }
        fun alpha(path: String): IntArray {
            val bitmap = BitmapFactory.decodeFile(path)
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            bitmap.recycle()
            return pixels.map(Color::alpha).toIntArray()
        }
        try {
            awaitEditor()
            compose.onNodeWithTag("cutout_tool_keep").assertIsDisplayed()
            compose.onAllNodesWithText("Tap the subject", substring = true).assertCountEquals(0)
            action("cutout_overflow"); action("cutout_start_empty")
            action("cutout_tool_keep"); centerMark()
            action("cutout_tool_remove")
            // A distinct user Remove gesture. The point lies on the image's upper central background.
            compose.onNodeWithTag("cutout_editor_canvas").performTouchInput { click(Offset(center.x, height * .2f)) }
            action("cutout_refine")
            compose.waitUntil(30_000) { runCatching { compose.onNodeWithTag("cutout_apply").assertIsEnabled() }.isSuccess }
            compose.onAllNodesWithText("Could not refine", substring = true).assertCountEquals(0)
            DesignCapture.capture(compose, "editor-${asset.removeSuffix(".jpg")}-manual-refined-light",
                hasTestTag("cutout_apply"), "Production editor after offline native Keep/Remove refinement",
                ThemeMode.LIGHT, "cover-editor", "component")
            val first = apply()
            val baseline = alpha(first)
            assertTrue("Native edit must retain foreground", baseline.any { it > 128 })
            assertTrue("Native edit must remove background", baseline.count { it == 0 } > baseline.size / 20)

            reopen(first)
            touchUp(); action("cutout_tool_remove")
            compose.onNodeWithTag("cutout_undo").assertDoesNotExist()
            compose.onNodeWithTag("cutout_editor_canvas").performTouchInput {
                down(0, center - Offset(24f, 0f)); down(1, center + Offset(24f, 0f))
                moveTo(0, center - Offset(48f, 0f)); moveTo(1, center + Offset(48f, 0f))
                up(0); up(1)
            }
            compose.onNodeWithTag("cutout_undo").assertDoesNotExist()
            // Pinch must not leave a partial brush stroke or phantom Undo checkpoint.
            action("cutout_overflow"); action("cutout_zoom_reset")
            centerMark(); action("cutout_undo")
            val undone = apply()
            assertNotEquals(first, undone)
            assertArrayEquals("Undo restores saved alpha exactly", baseline, alpha(undone))

            reopen(undone)
            touchUp(); action("cutout_tool_remove"); centerMark()
            val removed = apply()
            val afterRemove = alpha(removed)
            assertTrue("Re-edit changes actual saved alpha", afterRemove.indices.any { afterRemove[it] < baseline[it] })
            assertEquals(removed, PlayerCoverCutouts(app).find(id, uri))

            reopen(removed)
            touchUp(); action("cutout_tool_keep"); centerMark()
            val kept = apply()
            val afterKeep = alpha(kept)
            assertTrue("Keep restores actual original foreground", afterKeep.indices.any { afterKeep[it] > afterRemove[it] })
            assertArrayEquals("Original cover file stays unchanged", originalBytes, source.readBytes())
            runBlocking { store.restore(id, uri) }
            assertNull(PlayerCoverCutouts(app).find(id, uri))
            assertArrayEquals(originalBytes, source.readBytes())
        } finally {
            compose.runOnIdle { open = false }
            runBlocking { store.restore(id, uri) }
            source.delete()
        }
    }
}
