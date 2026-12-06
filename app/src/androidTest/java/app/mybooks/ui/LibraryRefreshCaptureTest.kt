package app.mybooks.ui

import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.playback.AudioService
import app.mybooks.playback.PlaybackConnection
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/** Actual listener navigation on an isolated package; fixture cleanup never clears unrelated data. */
class LibraryRefreshCaptureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun emptyAndPopulatedOnDeviceOfferScanAndPullRefresh() {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        assumeTrue(runBlocking { app.library.dao.allBooks().isEmpty() })
        val settings = app.preferences.state.value
        val audio = File(app.filesDir, "refresh-${UUID.randomUUID()}.wav")
        InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input -> audio.outputStream().use(input::copyTo) }
        val book = Book(title = "The Lantern Keeper", author = "Morgan Rivers", positionMs = 1200,
            tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), audio.name, 4000, managed = true)))
        var connection: PlaybackConnection? = null
        var selectedFolder: String? = null
        fun capture(name: String) = DesignCapture.capture(compose, name, hasContentDescription("Scan audiobook folder"),
            "Actual listener On device navigation; ${if (runBlocking { app.library.dao.allBooks().isEmpty() }) "empty" else "one local WAV"}; ${if (app.preferences.state.value.folder == null) "no configured folder" else "SAF folder configured"}",
            ThemeMode.DARK, "library-refresh")
        fun cancelPicker() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            compose.waitUntil(15_000) {
                instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == "com.android.documentsui"
            }
            instrumentation.uiAutomation.executeShellCommand("input keyevent 4").close()
            DesignCapture.awaitDisplayed(compose, hasContentDescription("Scan audiobook folder"))
        }
        fun pickerClick(label: String) {
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                if (node == null) return null
                if (node.text?.toString().equals(label, true) || node.contentDescription?.toString().equals(label, true)) return node
                for (i in 0 until node.childCount) find(node.getChild(i))?.let { return it }
                return null
            }
            val deadline = SystemClock.uptimeMillis() + 15_000
            var found: AccessibilityNodeInfo? = null
            while (found == null && SystemClock.uptimeMillis() < deadline) {
                found = find(automation.rootInActiveWindow)
                if (found == null) SystemClock.sleep(100)
            }
            val target = checkNotNull(found) { "Folder picker missing: $label" }
            val bounds = Rect().also(target::getBoundsInScreen)
            check(!bounds.isEmpty) { "Folder picker has no click bounds: $label" }
            automation.executeShellCommand("input tap ${bounds.centerX()} ${bounds.centerY()}")
                .use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }

        }
        try {
            app.preferences.update(settings.copy(theme = ThemeMode.DARK, folder = null, folderName = "No folder selected", librarySort = LibrarySort.ADDED))
            compose.runOnUiThread { compose.activity.enableEdgeToEdge(); connection = PlaybackConnection(app) }
            DesignCapture.launchListener(compose, app, requireNotNull(connection))
            DesignCapture.awaitDisplayed(compose, hasText("On device") and hasClickAction())
            compose.onNode(hasText("On device") and hasClickAction()).performScrollTo().performClick()
            DesignCapture.awaitDisplayed(compose, hasContentDescription("Scan audiobook folder"))
            capture("library-refresh-on-device-empty")
            compose.onNodeWithContentDescription("Scan audiobook folder").performClick()
            cancelPicker()
            runBlocking { app.library.dao.save(book) }
            DesignCapture.awaitDisplayed(compose, hasText(book.title))
            capture("library-refresh-on-device-populated")
            compose.onNodeWithContentDescription("Scan audiobook folder").performClick()
            cancelPicker()
            compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasContentDescription("Scan audiobook folder"))).performTouchInput { swipeDown(startY = height * .2f, endY = height * .9f, durationMillis = 600) }
            cancelPicker()
            compose.runOnIdle { check(runBlocking { app.library.dao.book(book.id) }?.positionMs == 1200L) }
            // The runner stages only this task-owned WAV directory in the emulator Downloads folder.
            compose.onNodeWithContentDescription("Scan audiobook folder").performClick()
            pickerClick("Show roots")
            pickerClick("Downloads")
            pickerClick("KvekkRefresh20261106")
            pickerClick("Select")
            compose.waitUntil(30_000) { app.preferences.state.value.folder != null }
            selectedFolder = app.preferences.state.value.folder
            fun imported() = runBlocking { app.library.dao.allBooks().filter { candidate -> candidate.tracks.any { it.uri.contains("KvekkRefresh20261106") } } }
            compose.waitUntil(30_000) { imported().size == 1 }
            val scanned = imported().single()
            runBlocking { app.library.dao.persistProgress(PlaybackProgress(scanned.id, 0, 2100, 99)) }
            DesignCapture.awaitDisplayed(compose, hasText(scanned.title))
            capture("library-refresh-folder-imported")
            compose.onNodeWithContentDescription("Scan audiobook folder").performClick()
            DesignCapture.awaitDisplayed(compose, hasContentDescription("Scan audiobook folder") and isEnabled())
            DesignCapture.awaitDisplayed(compose, hasText("Added 0 audiobooks.", substring = true))
            compose.waitForIdle()
            check(imported().size == 1) { "Repeat scan duplicated the recording" }
            check(imported().single().id == scanned.id && imported().single().positionMs == 2100L) { "Repeat scan lost recording identity or progress" }
        } finally {
            connection?.let { compose.runOnUiThread { it.stop(); it.release() } }
            app.stopService(Intent(app, AudioService::class.java))
            runBlocking { app.library.dao.book(book.id)?.let { app.library.dao.removeBook(it) } }
            runBlocking {
                app.library.dao.allBooks().filter { candidate -> candidate.tracks.any { it.uri.contains("KvekkRefresh20261106") } }.forEach { app.library.dao.removeBook(it) }
            }
            selectedFolder?.let { uri -> runCatching { app.contentResolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } }
            audio.delete()
            app.preferences.update(settings)
        }
    }
}
