package app.mybooks.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import app.mybooks.playback.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File

class OutputEqualizerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private var connection: PlaybackConnection? = null
    private var book: Book? = null
    private var audio: File? = null

    @Before fun setup() {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        compose.runOnUiThread { app.sound.setPerOutput(false); app.sound.setOutput(null); app.sound.restore(SoundSettings()) }
    }
    @After fun cleanup() {
        if (app.packageName != "app.mybooks.redesignqa") return
        compose.runOnUiThread { connection?.stop(); connection?.release(); app.sound.setPerOutput(false); app.sound.setOutput(null); app.sound.restore(SoundSettings()) }
        app.stopService(Intent(app, AudioService::class.java))
        book?.let { runBlocking { app.library.dao.removeBook(it) }; ListeningHistory.get(app).removeBook(it.id) }
        audio?.delete()
    }
    private fun show() = compose.setContent {
        val settings by app.sound.state.collectAsStateWithLifecycle()
        AppTheme(ThemeMode.DARK) { EqualizerSheet(settings, app.sound, false, {}) }
    }
    private fun screenshot(name: String) {
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        Thread.sleep(350)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.getExternalFilesDir(null), "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun respondToPermission(buttonId: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val info = automation.serviceInfo
        info.flags = info.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        automation.serviceInfo = info
        var button: android.view.accessibility.AccessibilityNodeInfo? = null
        compose.waitUntil(5_000) {
            button = automation.rootInActiveWindow?.findAccessibilityNodeInfosByViewId(
                "com.android.permissioncontroller:id/$buttonId")?.firstOrNull { it.isVisibleToUser }
            button != null
        }
        assertTrue(button!!.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
    }

    @Test fun unknownOutputDisablesOnlyEqualizerAndKeepsGlobalDefaults() {
        compose.runOnUiThread { app.sound.setBand(0, 3f) }
        show()
        compose.onNodeWithContentDescription("Remember EQ & balance per output").assertIsOff().performClick()
        compose.onNodeWithText("Play audio to identify the output").assertIsDisplayed()
        if (android.os.Build.VERSION.SDK_INT >= 31 && androidx.core.content.ContextCompat.checkSelfPermission(app,
                android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            compose.onNodeWithText("Allow Bluetooth device profiles").performClick()
            respondToPermission("permission_deny_button")
            compose.onNodeWithText("Allow Bluetooth device profiles").assertIsDisplayed().performClick()
            respondToPermission("permission_allow_button")
            compose.waitUntil(5_000) { androidx.core.content.ContextCompat.checkSelfPermission(app,
                android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED }
            compose.onNodeWithText("Allow Bluetooth device profiles").assertDoesNotExist()
        }
        compose.onNodeWithContentDescription("Bass level").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Enable equalizer").assertIsNotEnabled()
        compose.onNodeWithText("Reset").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Pitch").performScrollTo().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(-2f) }
        assertEquals(-2f, app.sound.globalSettings().pitchSemitones)
        assertEquals(3f, app.sound.globalSettings().gainsDb[0])
        compose.onNodeWithContentDescription("Remember EQ & balance per output").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Bass level").assertIsEnabled()
        assertEquals(3f, app.sound.state.value.gainsDb[0])
    }

    @Test fun actualPlaybackIdentifiesSpeakerAndAppliesItsPersistedEqualizer() {
        audio = File(app.filesDir, "output-eq.wav").also { file ->
            InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input -> file.outputStream().use(input::copyTo) }
        }
        book = Book(title = "Output equalizer check", tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), "Test audio", 4000)))
        runBlocking { app.library.dao.save(book!!) }
        compose.runOnUiThread { app.sound.setBand(0, 2f); app.sound.setPerOutput(true); connection = PlaybackConnection(app).also { it.play(book!!) } }
        compose.waitUntil(15_000) { connection!!.state.value.playing && connection!!.position.value > 100 && app.sound.output.value != null }
        compose.runOnUiThread { connection!!.pause() }
        val route = app.sound.output.value!!
        assertEquals("builtin:speaker", route.key)
        show()
        compose.onNodeWithText("Equalizer for Built-in speaker").assertIsDisplayed()
        compose.onNodeWithContentDescription("Bass level").performSemanticsAction(SemanticsActions.SetProgress) { it(-5f) }
        assertEquals(-5f, app.sound.state.value.gainsDb[0])
        assertEquals(2f, app.sound.globalSettings().gainsDb[0])
        screenshot("device-equalizer-walnut")
        val recreated = SoundControls(app)
        assertTrue(recreated.perOutput.value)
        recreated.setOutput(route)
        assertEquals(-5f, recreated.state.value.gainsDb[0])
        compose.onNodeWithContentDescription("Remember EQ & balance per output").performClick()
        assertEquals(2f, app.sound.state.value.gainsDb[0])
        compose.onNodeWithContentDescription("Remember EQ & balance per output").performClick()
        assertEquals(-5f, app.sound.state.value.gainsDb[0])
        compose.runOnUiThread { connection!!.toggle() }
        compose.waitUntil(10_000) { connection!!.state.value.playing && connection!!.position.value > 400 }
        assertEquals(route, app.sound.output.value)
        assertNull(connection!!.state.value.error)
    }
}
