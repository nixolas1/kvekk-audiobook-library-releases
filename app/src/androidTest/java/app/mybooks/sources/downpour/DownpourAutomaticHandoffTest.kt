package app.mybooks.sources.downpour

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Constructed provider handoff. No browser, account, network request or media transfer. */
class DownpourAutomaticHandoffTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun existingDestinationQueuesOnceWithoutConfirmation() {
        var enqueues = 0
        var queued = 0
        var refresh by mutableIntStateOf(0)
        compose.setContent {
            Text("Sample handoff host ${refresh}")
            DownpourAutomaticFileHandoff("https://www.downpour.com/downloads/fixture-complete.mp3", true,
                chooseFolder = { error("Existing destination must be reused") }, enqueue = { enqueues++ },
                onQueued = { queued++ }, onError = { error("Fixture enqueue should succeed") })
        }
        compose.waitUntil(5_000) { queued == 1 }
        compose.runOnIdle { refresh++ }
        compose.waitForIdle()
        compose.onNodeWithText("Download audio").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, enqueues); assertEquals(1, queued) }
    }

    @Test fun missingDestinationRequestsFolderThenQueuesWithoutAnotherAction() {
        var destination by mutableStateOf(false)
        var choices = 0
        var enqueues = 0
        compose.setContent {
            Text("Sample folder handoff")
            DownpourAutomaticFileHandoff("https://www.downpour.com/downloads/fixture-complete.mp3", destination,
                chooseFolder = { choices++ }, enqueue = { enqueues++ }, onQueued = {},
                onError = { error("Fixture enqueue should succeed") })
        }
        compose.waitUntil(5_000) { choices == 1 }
        compose.runOnIdle { assertEquals(0, enqueues); destination = true }
        compose.waitUntil(5_000) { enqueues == 1 }
        compose.onNodeWithText("Download audio").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, choices); assertEquals(1, enqueues) }
    }
}
