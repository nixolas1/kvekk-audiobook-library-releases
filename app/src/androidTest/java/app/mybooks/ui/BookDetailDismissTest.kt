package app.mybooks.ui

import app.mybooks.design.DesignCapture
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.ThemeMode
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class BookDetailDismissTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun smallSlowPullAndContentScrollStayButDragFlingAndBackDismiss() {
        assumeTrue(InstrumentationRegistry.getInstrumentation().targetContext.packageName == "app.mybooks.redesignqa")
        val open = mutableStateOf(true)
        compose.setContent {
            AppTheme(ThemeMode.DARK) {
                if (open.value) BookDetailSheet({ open.value = false }) {
                    Column(Modifier.fillMaxSize().testTag("detail-content").verticalScroll(rememberScrollState())) {
                        repeat(50) { Text("Book information $it") }
                    }
                }
            }
        }
        val density = compose.activity.resources.displayMetrics.density
        compose.onNodeWithText("Book details").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close book details").assertDoesNotExist()
        // Scrolling the content upward must not accidentally dismiss its containing sheet.
        compose.onNodeWithTag("detail-content").performTouchInput { swipeUp(durationMillis = 400) }
        compose.runOnIdle { org.junit.Assert.assertTrue(open.value) }
        compose.onNodeWithText("Book information 0").performScrollTo()
        compose.onNodeWithContentDescription("Drag handle").assertIsDisplayed().performTouchInput {
            down(center)
            moveTo(center + Offset(0f, 90 * density), delayMillis = 1_200)
            advanceEventTime(250)
            up()
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Drag handle").assertIsDisplayed()
        // Normal deliberate drag still closes, even when released without fling velocity.
        compose.onNodeWithContentDescription("Drag handle").performTouchInput {
            down(center)
            moveTo(center + Offset(0f, 220 * density), delayMillis = 700)
            advanceEventTime(250)
            up()
        }
        compose.waitForIdle()
        compose.runOnIdle { assertFalse(open.value); open.value = true }
        compose.onNodeWithContentDescription("Drag handle").assertIsDisplayed()
        DesignCapture.pressBack()
        compose.waitForIdle()
        compose.runOnIdle { assertFalse(open.value); open.value = true }
        compose.onNodeWithContentDescription("Drag handle").performTouchInput {
            swipe(center, center + Offset(0f, 90 * density), durationMillis = 100)
        }
        compose.waitForIdle()
        compose.runOnIdle { assertFalse(open.value) }
    }
}
