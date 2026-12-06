package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignComponent
import app.mybooks.playback.LocalAudioOutput
import app.mybooks.playback.LocalAudioOutputState
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** A route preference must never masquerade as confirmed AudioTrack output. */
class LocalAudioOutputUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Before fun isolatedPackageOnly() {
        check(InstrumentationRegistry.getInstrumentation().targetContext.packageName == "app.mybooks.redesignqa")
    }
    @Test fun requestingOutputKeepsObservedRouteUntilConfirmedAndDisconnectRemovesIt() {
        val speaker = LocalAudioOutput(1, "Phone speaker")
        val headset = LocalAudioOutput(2, "Fixture headphones")
        val state = mutableStateOf(LocalAudioOutputState(listOf(speaker, headset), actual = 1))
        var selected: Int? = null
        compose.setContent { DesignComponent(ThemeMode.DARK) { Column {
            LocalOutputRows(state.value, false) { selected = it }
        } } }
        compose.onNodeWithTag("local-output-2").performClick()
        compose.runOnIdle {
            assertEquals(2, selected)
            state.value = state.value.copy(preferred = 2)
        }
        compose.onNodeWithTag("local-output-1").assertTextContains("Active output")
        compose.onNodeWithTag("local-output-2").assertTextContains("Requested · Android chooses the active route")
        compose.runOnIdle { state.value = state.value.copy(actual = 2) }
        compose.onNodeWithTag("local-output-2").assertTextContains("Active output")
        compose.onNodeWithText("Requested · Android chooses the active route").assertDoesNotExist()
        compose.onNodeWithText("Use Android default").performClick()
        compose.runOnIdle {
            assertEquals(-1, selected)
            state.value = LocalAudioOutputState(listOf(speaker), actual = 1)
        }
        compose.onNodeWithTag("local-output-2").assertDoesNotExist()
        compose.onNodeWithText("Use Android default").assertDoesNotExist()
    }
}
