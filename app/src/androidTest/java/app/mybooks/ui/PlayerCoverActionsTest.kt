package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PlayerCoverActionsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun longPressSelectsCoverWithoutTogglingAndTapStillToggles() {
        check(compose.activity.packageName.endsWith("coverqa")) { "Use isolated coverqa package" }
        var toggles = 0
        var selections = 0
        compose.setContent {
            Box(Modifier.size(200.dp).testTag("cover").playerCoverActions(true,
                onToggle = { toggles++ }, onChangeCover = { selections++ }))
        }
        compose.onNodeWithTag("cover").performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(1, selections); assertEquals(0, toggles) }
        compose.onNodeWithTag("cover").performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, selections); assertEquals(1, toggles) }
    }
}
