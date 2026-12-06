package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class PlayerSheetGestureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun dragReturnsOrDismissesAndReopensWithoutStealingSeek() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        var open by mutableStateOf(true)
        var seek by mutableFloatStateOf(.5f)
        compose.setContent {
            AppTheme(app.mybooks.data.ThemeMode.LIGHT) {
                PlayerSheet(open, { open = false }, null) { _, handle ->
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Box(Modifier.fillMaxWidth().height(100.dp).then(handle).testTag("drag-handle"))
                        Slider(seek, { seek = it }, Modifier.testTag("seek"))
                        Spacer(Modifier.height(1300.dp))
                    }
                }
            }
        }
        compose.onNodeWithTag("drag-handle").performTouchInput {
            swipe(center, center + Offset(0f, 55f), 800)
        }
        compose.waitForIdle()
        compose.runOnIdle { check(open) }
        compose.onNodeWithTag("seek").performTouchInput { swipeLeft() }
        compose.runOnIdle { check(open); check(seek < .5f) }
        compose.onNodeWithTag("drag-handle").performTouchInput {
            swipe(center, center + Offset(0f, 700f), 800)
        }
        compose.waitForIdle()
        compose.runOnIdle { check(!open); open = true }
        compose.waitForIdle()
        compose.onNodeWithTag("player-sheet").assertExists()
        compose.onNodeWithTag("drag-handle").performTouchInput {
            down(center)
            moveTo(center + Offset(0f, 80f), 300)
            cancel()
        }
        compose.waitForIdle()
        compose.runOnIdle { check(open) }

        // Interruption and reversal must settle to the latest requested state.
        compose.runOnIdle { open = false }
        compose.mainClock.advanceTimeBy(80)
        compose.runOnIdle { open = true }
        compose.waitForIdle()
        compose.onNodeWithTag("drag-handle").assertIsDisplayed()
    }
    @Test fun navigationPeeksWithDragAndReversesWithoutAcceptingTabTaps() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        var open by mutableStateOf(true)
        var taps = 0
        compose.setContent {
            AppTheme(app.mybooks.data.ThemeMode.LIGHT) {
                PlayerSheet(open, { open = false }, null,
                    bottomNavigation = {
                        Box(Modifier.fillMaxWidth().height(120.dp)) {
                            Button({ taps++ }, Modifier.fillMaxSize(), colors = ButtonDefaults.buttonColors(containerColor = Color.Cyan)) { Text("Overlay tab") }
                        }
                    }) { _, handle ->
                    Box(Modifier.fillMaxWidth().height(100.dp).then(handle).testTag("drag-handle"))
                }
            }
        }
        fun visibleNavigationPixels(): Int {
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            return (0 until image.height).count { image.getPixel(image.width / 2, it) == android.graphics.Color.CYAN }
        }
        val hidden = visibleNavigationPixels()
        val origin = compose.onNodeWithTag("drag-handle").fetchSemanticsNode().boundsInRoot.center
        compose.onNodeWithTag("drag-handle").performTouchInput {
            down(center)
            repeat(12) { moveTo(center + Offset(0f, (it + 1) * 25f), 40) }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        val early = visibleNavigationPixels()
        compose.onRoot().performTouchInput { repeat(14) { moveTo(origin + Offset(0f, 300f + (it + 1) * 25f), 40) } }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        val middle = visibleNavigationPixels()
        check(hidden == 0 && early > hidden && middle > early) { "rendered navigation pixels hidden=$hidden early=$early middle=$middle" }
        compose.onRoot().performTouchInput { repeat(11) { moveTo(origin + Offset(0f, 650f - (it + 1) * 30f), 40) } }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        val reversing = visibleNavigationPixels()
        check(reversing < middle) { "rendered reversal pixels middle=$middle reversing=$reversing" }
        compose.onRoot().performTouchInput { cancel() }
        compose.waitForIdle()
        compose.runOnIdle { check(open); check(taps == 0) }
        compose.onNodeWithText("Overlay tab").assertDoesNotExist()
    }

}
