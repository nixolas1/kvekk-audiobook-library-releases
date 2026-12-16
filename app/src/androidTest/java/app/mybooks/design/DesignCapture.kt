package app.mybooks.design

import android.os.Build
import android.os.SystemClock
import android.view.Choreographer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.ThemeMode
import app.mybooks.playback.PlaybackConnection
import app.mybooks.ui.AppTheme
import app.mybooks.ui.MyAudiobooks
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A component fixture supplies the same content color and safe insets as the app shell. */
@Composable internal fun DesignComponent(theme: ThemeMode, content: @Composable () -> Unit) {
    AppTheme(theme) { Surface(Modifier.fillMaxSize()) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().safeDrawingPadding()) { content() }
    } }
}

/** Shared capture contract consumed by scripts/ui_design_check.py. Screens are the default evidence. */
internal object DesignCapture {
    /** Pass -e captureTheme LIGHT, DARK or BLACK for a bounded representative-theme review. */
    fun reviewThemes(): List<Pair<ThemeMode, String>> {
        val themes = listOf(ThemeMode.LIGHT to "light", ThemeMode.DARK to "dark", ThemeMode.BLACK to "oled")
        val selected = InstrumentationRegistry.getArguments().getString("captureTheme") ?: return themes
        return themes.filter { it.first.name.equals(selected, ignoreCase = true) || it.second.equals(selected, ignoreCase = true) }
            .also { require(it.isNotEmpty()) { "captureTheme must be LIGHT, DARK or BLACK" } }
    }
    fun launchListener(rule: ComposeContentTestRule, app: AudiobookApp, playback: PlaybackConnection) {
        check(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.libbydesignqa", "app.mybooks.dialqa", "app.mybooks.coverqa", "app.mybooks.workshopqa", "app.mybooks.frogqa"))
        app.welcome.finish(skipped = true)
        rule.setContent { MyAudiobooks(app, playback) }
    }

    fun awaitDisplayed(rule: ComposeTestRule, ready: SemanticsMatcher) {
        rule.waitUntil(15_000) {
            runCatching { rule.onAllNodes(ready).onFirst().assertIsDisplayed() }.isSuccess
        }
    }

    fun pressBack() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        instrumentation.waitForIdleSync()
    }

    fun openProfileSection(rule: ComposeTestRule, section: String) {
        val profile = hasText("Profile") and hasClickAction()
        awaitDisplayed(rule, profile)
        rule.onNode(profile).performClick()
        val action = hasText(section) and hasClickAction()
        rule.waitUntil(15_000) { rule.onAllNodes(action).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(action).performScrollTo()
        awaitDisplayed(rule, action)
        rule.onNode(action).performClick()
    }

    fun capture(rule: ComposeTestRule, name: String, ready: SemanticsMatcher, readyState: String,
        theme: ThemeMode, fixtureCase: String = "component", captureScope: String = "full-screen") {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.libbydesignqa", "app.mybooks.dialqa", "app.mybooks.coverqa", "app.mybooks.workshopqa", "app.mybooks.frogqa"))
        check(context.resources.configuration.fontScale == 1f) { "Design checks require normal text size." }
        awaitDisplayed(rule, ready)
        rule.waitForIdle()
        fun nextPresentedFrame() {
            val presented = CountDownLatch(1)
            instrumentation.runOnMainSync {
                Choreographer.getInstance().postFrameCallback {
                    Choreographer.getInstance().postFrameCallback { presented.countDown() }
                }
            }
            check(presented.await(3, TimeUnit.SECONDS)) { "No presented frame before capture." }
            instrumentation.waitForIdleSync()
        }
        nextPresentedFrame()
        var bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        if (captureScope == "full-screen") {
            // Native windows can still fade after Compose is idle. Observe pixels until settled.
            val deadline = SystemClock.uptimeMillis() + 3_000
            var unchanged = 0
            while (unchanged < 2 && SystemClock.uptimeMillis() < deadline) {
                nextPresentedFrame()
                val next = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                unchanged = if (bitmap.sameAs(next)) unchanged + 1 else 0
                bitmap.recycle(); bitmap = next
            }
            if (unchanged < 2) { bitmap.recycle(); error("Screen did not settle; inspect the expected state before capturing.") }
        }
        val stem = name.removeSuffix(".png")
        val output = File(context.getExternalFilesDir(null), "design-captures").apply { mkdirs() }
        try {
            File(output, "$stem.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            File(output, "$stem.json").writeText(JSONObject()
                .put("schemaVersion", 1).put("fixtureCase", fixtureCase).put("name", stem)
                // Bump the ID when a case's sample data or initial settings change.
                .put("fixtureDataId", when (fixtureCase) {
                    "book-details" -> "lantern-owned-audible-v1"
                    "backup" -> "empty-portable-backup-v1"
                    "sources" -> "one-saved-book-signed-out-all-sources-v1"
                    "folder-import" -> "named-readonly-folder-v1"
                    "library-header" -> "dec03-list-selection-and-continue-navigation-v1"
                    else -> "isolated-components-v1"
                })
                .put("theme", theme.name).put("fontScale", context.resources.configuration.fontScale)
                .put("captureScope", captureScope).put("readyState", readyState)
                .put("packageName", context.packageName).put("sdkInt", Build.VERSION.SDK_INT)
                .put("widthPx", bitmap.width).put("heightPx", bitmap.height).put("sampleData", true).toString(2))
        } finally { bitmap.recycle() }
    }
}
