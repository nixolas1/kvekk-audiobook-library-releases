package app.mybooks

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.Book
import app.mybooks.data.Preferences
import app.mybooks.downloads.LibbyDownloadMethod
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.playback.PlaybackConnection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LibbyDownloadOptionsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun defaultAndOptInPersistInActualLibbyOptionsWithEmptyAndPopulatedLibrary() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "app.mybooks.libbydesignqa")
        val app = context.applicationContext as AudiobookApp
        val original = app.preferences.state.value
        val book = Book(title = "Synthetic saved audiobook")
        val playback = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { PlaybackConnection(context) }
        try {
            assertEquals(LibbyDownloadMethod.NATIVE, Preferences(context).state.value.libbyDownloadMethod)
            assertFalse("Fresh-install default keeps original parts", Preferences(context).state.value.libbySingleM4b)
            app.preferences.update(original.copy(theme = ThemeMode.DARK))
            DesignCapture.launchListener(compose, app, playback)
            DesignCapture.openProfileSection(compose, "Sources")
            val sourceName = app.sources.sources.value.first { it.id == "no.deichman.libby" }.name
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(sourceName))
            compose.onNodeWithText(sourceName).performClick()
            compose.onNodeWithText("Native").assertIsSelected().assertIsDisplayed()
            compose.onNodeWithText("Web").performClick().assertIsSelected()
            assertEquals(LibbyDownloadMethod.WEB, Preferences(context).state.value.libbyDownloadMethod)
            val toggle = compose.onNodeWithContentDescription("Save as a single M4B")
            toggle.assertIsOff().assertIsDisplayed()
            compose.onNodeWithText("Joins audio parts after downloading, adding extra preparation time.").assertIsDisplayed()
            DesignCapture.capture(compose, "libby-original-parts-default-dark", hasContentDescription("Save as a single M4B"),
                "Actual Sources > Libby options, empty library, original-parts default", ThemeMode.DARK, "libby-download-options")
            toggle.performClick().assertIsOn()
            assertTrue(Preferences(context).state.value.libbySingleM4b)
            app.library.dao.save(book)
            DesignCapture.pressBack()
            compose.onNodeWithText(sourceName).performClick()
            toggle.assertIsOn().assertIsDisplayed()
            assertEquals(LibbyDownloadMethod.WEB, Preferences(context).state.value.libbyDownloadMethod)
            compose.onNodeWithText("Web").assertIsSelected()
            compose.onNodeWithText("Native").performClick().assertIsSelected()
            assertEquals(LibbyDownloadMethod.NATIVE, Preferences(context).state.value.libbyDownloadMethod)
            DesignCapture.capture(compose, "libby-single-m4b-enabled-dark", hasContentDescription("Save as a single M4B"),
                "Actual Sources > Libby options, synthetic saved book present, persistent M4B opt-in", ThemeMode.DARK, "libby-download-options")
            toggle.performClick().assertIsOff()
            assertFalse(Preferences(context).state.value.libbySingleM4b)
        } finally {
            app.library.dao.removeBook(book)
            app.preferences.update(original)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { playback.release() }
        }
    }
}
