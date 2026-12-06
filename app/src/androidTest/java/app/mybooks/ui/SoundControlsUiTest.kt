package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.ThemeMode
import app.mybooks.playback.SoundControls
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

/** Use only a disposable emulator: exercises the actual persisted sound controls through Compose. */
class SoundControlsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun capture(name: String) {
        compose.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(compose.activity.getExternalFilesDir(null), "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    @Test fun slidersChangeSoundAndResetRestoresNeutral() {
        val app = compose.activity.application as AudiobookApp
        val controls = app.sound
        compose.runOnUiThread { controls.reset() }
        compose.setContent {
            val settings by controls.state.collectAsState()
            AppTheme(ThemeMode.DARK) { EqualizerSheet(settings, controls, false, {}) }
        }
        try {
            capture("eq-collapsed")
            compose.onNodeWithContentDescription("Voice level").assertDoesNotExist()
            compose.onNodeWithText("More bands").performClick()
            compose.onNodeWithContentDescription("Voice level").assertExists()
            capture("eq-expanded")
            compose.onNodeWithText("Fewer bands").performClick()
            compose.onNodeWithContentDescription("Voice level").assertDoesNotExist()
            compose.onNodeWithContentDescription("Bass level").performSemanticsAction(SemanticsActions.SetProgress) { it(-6f) }
            compose.runOnIdle { assertEquals(-6f, controls.state.value.gainsDb[0]); assertTrue(controls.state.value.enabled) }
            compose.onNodeWithContentDescription("Treble level").performSemanticsAction(SemanticsActions.SetProgress) { it(-4f) }
            compose.onNodeWithContentDescription("Pitch").assert(SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo,
                androidx.compose.ui.semantics.ProgressBarRangeInfo(0f, -4f..4f, 15)))
            compose.onNodeWithContentDescription("Pitch").performSemanticsAction(SemanticsActions.SetProgress) { it(-4f) }
            compose.onNodeWithContentDescription("Loudness").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
            compose.runOnIdle { assertEquals(3, controls.state.value.loudnessLevel) }
            capture("eq-loudness")
            compose.onNodeWithContentDescription("Balance").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(.45f) }
            compose.runOnIdle {
                assertEquals(-4f, controls.state.value.gainsDb[4])
                assertEquals(-4f, controls.state.value.pitchSemitones)
                assertEquals(.45f, controls.state.value.balance)
                // A new controller reads the same settings; screen recreation cannot silently reset audio.
                assertEquals(controls.state.value, SoundControls(app).state.value)
            }
            compose.onNodeWithContentDescription("Enable equalizer").performScrollTo().performClick()
            compose.runOnIdle { assertFalse(controls.state.value.enabled); assertEquals(-4f, controls.state.value.pitchSemitones) }
            compose.onNodeWithText("Reset").performClick()
            compose.runOnIdle {
                assertTrue(controls.state.value.gainsDb.all { it == 0f })
                assertEquals(0f, controls.state.value.pitchSemitones)
                assertEquals(0f, controls.state.value.balance)
                assertEquals(0, controls.state.value.loudnessLevel)
            }
        } finally { compose.runOnUiThread { controls.reset() } }
    }
}
