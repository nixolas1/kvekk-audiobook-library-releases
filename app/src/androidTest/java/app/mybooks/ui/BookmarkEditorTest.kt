package app.mybooks.ui

import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.activity.ComponentActivity
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.Bookmark
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class BookmarkEditorTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun nameFocusesOnEachCreateAndEditOpeningWithoutStealingNoteFocus() {
        val open = mutableStateOf(true)
        val existing = mutableStateOf<Bookmark?>(null)
        val recompose = mutableStateOf(0)
        compose.setContent { MaterialTheme {
            if (open.value) {
                Text("Revision ${recompose.value}")
                BookmarkEditor(BookmarkDraft(existing.value, 0, 60_000), "Bookmark at 1:00",
                    onDismiss = { open.value = false }, onSave = { _, _ -> open.value = false })
            }
        } }
        compose.onNodeWithText("Name").assertIsFocused()
        capture("bookmark-create-autofocus")
        compose.onNodeWithText("Name").performTextInput("My spot")
        compose.onNodeWithText("Note (optional)").performClick().performTextInput("Remember this")
        compose.runOnIdle { recompose.value++ }
        compose.onNodeWithText("Note (optional)").assertIsFocused()
        compose.onNodeWithText("My spot").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { open.value = true }
        compose.onNodeWithText("Name").assertIsFocused()
        compose.onNodeWithText("My spot").assertDoesNotExist()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            existing.value = Bookmark(bookId = "test", title = "Saved name", note = "Saved note", trackIndex = 0, positionMs = 60_000)
            open.value = true
        }
        compose.onNodeWithText("Name").assertIsFocused()
        compose.onNodeWithText("Saved name").assertExists()
        compose.onNodeWithText("Saved note").assertExists()
        capture("bookmark-edit-autofocus")
    }

    @Test fun cancelRenameKeepsAlreadySavedBookmarkAndPosition() {
        val saved = Bookmark(bookId = "test", title = "Bookmark at 1:00", trackIndex = 2, positionMs = 60_000)
        var persisted = saved
        val open = mutableStateOf(true)
        compose.setContent { MaterialTheme {
            if (open.value) BookmarkEditor(BookmarkDraft(persisted, persisted.trackIndex, persisted.positionMs),
                "Bookmark at 1:00", onDismiss = { open.value = false },
                onSave = { title, note -> persisted = persisted.copy(title = title, note = note); open.value = false })
        } }
        compose.onNodeWithText("Name").performTextReplacement("Changed but cancelled")
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(saved, persisted); open.value = true }
        compose.onNodeWithText("Name").performTextReplacement("Renamed")
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(saved.copy(title = "Renamed"), persisted) }
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        compose.waitUntil(timeoutMillis = 5_000) {
            ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(compose.activity.getExternalFilesDir(null), "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    @Test fun focusedBlankNameStillSavesDefaultTitle() {
        var saved: Pair<String, String>? = null
        compose.setContent { MaterialTheme {
            BookmarkEditor(BookmarkDraft(null, 0, 60_000), "Bookmark at 1:00", {}, { title, note -> saved = title to note })
        } }
        compose.onNodeWithText("Name").assertIsFocused()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals("Bookmark at 1:00" to "", saved) }
    }
}
