package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.Assume.assumeTrue

class WelcomeSessionHostTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun playerSuppressionRetainsPageDraftAndProviderButExplicitCloseResetsReplay() {
        assumeTrue(compose.activity.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.coverqa"))
        var visible by mutableStateOf(true)
        var closed by mutableStateOf(false)
        compose.setContent {
            Column {
                Button(onClick = { visible = !visible }) { Text(if (visible) "Open player" else "Close player") }
                if (closed) Button(onClick = { closed = false }) { Text("Replay setup") }
                WelcomeSessionHost(visible && !closed) { clear ->
                    var page by rememberSaveable { mutableIntStateOf(0) }
                    var draft by rememberSaveable { mutableStateOf("librivox") }
                    var server by rememberSaveable { mutableStateOf(false) }
                    Text("page=$page draft=$draft server=$server")
                    Button(onClick = { page = 1; draft = "goodreads"; server = true }) { Text("Open provider setup") }
                    Button(onClick = { clear(); closed = true }) { Text("Finish setup") }
                }
            }
        }
        compose.onNodeWithText("Open provider setup").performClick()
        compose.onNodeWithText("page=1 draft=goodreads server=true").assertIsDisplayed()
        compose.onNodeWithText("Open player").performClick()
        compose.onNodeWithText("page=1 draft=goodreads server=true").assertDoesNotExist()
        compose.onNodeWithText("Close player").performClick()
        compose.onNodeWithText("page=1 draft=goodreads server=true").assertIsDisplayed()
        compose.onNodeWithText("Finish setup").performClick()
        compose.onNodeWithText("Replay setup").performClick()
        compose.onNodeWithText("page=0 draft=librivox server=false").assertIsDisplayed()
    }
}
