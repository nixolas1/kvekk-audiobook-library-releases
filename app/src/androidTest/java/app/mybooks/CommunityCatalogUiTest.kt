package app.mybooks

import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Replaces the removed standalone tier editor with the picker’s explicit catalog opt-in. */
class CommunityCatalogUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun catalogNeedsExplicitLoadThenHasAnAccessibleReuseToggle() {
        var loads = 0
        var loaded by mutableStateOf(false)
        var enabled by mutableStateOf(true)
        compose.setContent { AppTheme(app.mybooks.data.ThemeMode.LIGHT) { Surface {
            CommunityCatalogSettings(loaded, enabled, false, null, { enabled = it }, { loads++; loaded = true })
        } } }
        compose.onNodeWithText("Load community catalog").assertIsDisplayed()
        assertEquals(0, loads)
        compose.onNodeWithText("Load community catalog").performClick()
        assertEquals(1, loads)
        compose.onNodeWithText("Saved catalog · scores stay on this device").assertIsDisplayed()
        compose.onNodeWithContentDescription("Use community LitRPG recommendations").assertIsOn().performClick().assertIsOff()
        assertFalse(enabled)
        compose.onNodeWithText("Rank series").assertDoesNotExist()
    }
}
