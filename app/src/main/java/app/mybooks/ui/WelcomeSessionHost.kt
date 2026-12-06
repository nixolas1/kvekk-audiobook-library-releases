package app.mybooks.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder

/** Keep setup's page and draft while a player/provider temporarily covers it. */
@Composable internal fun WelcomeSessionHost(visible: Boolean, content: @Composable (() -> Unit) -> Unit) {
    val state = rememberSaveableStateHolder()
    if (visible) state.SaveableStateProvider("welcome-session") {
        content { state.removeState("welcome-session") }
    }
}
