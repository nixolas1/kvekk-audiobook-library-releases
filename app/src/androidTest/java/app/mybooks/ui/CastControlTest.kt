package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.playback.CastUiState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CastControlTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun protectedBookStillOpensAudioOutputPicker() {
        assertOpensPicker(CastUiState(supported = true), "This protected book plays on this device.")
    }

    @Test fun deviceWithoutCastStillOffersBluetoothPicker() {
        assertOpensPicker(CastUiState(), null)
    }

    @Test fun noCastReceiversStillOffersAudioOutputPicker() {
        assertOpensPicker(CastUiState(supported = true), null)
    }

    @Test fun connectedCastKeepsStableOutputAction() {
        assertOpensPicker(CastUiState(supported = true, connectedTo = "Living room"), null)
    }

    private fun assertOpensPicker(state: CastUiState, reason: String?) {
        var opened = false
        var blocked = false
        compose.setContent { MaterialTheme {
            CastAction(state, reason, { blocked = true }, { opened = true })
        } }
        compose.onNodeWithContentDescription("Choose audio output").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(opened); assertFalse(blocked) }
    }
}
