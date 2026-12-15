package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import app.mybooks.assistant.NanoStatus
import app.mybooks.data.Book
import app.mybooks.data.LibrarySort
import app.mybooks.data.ListeningSettings
import app.mybooks.data.ThemeMode
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** The switch and the model block under it, driven with fake engine calls. */
class LibrarySuggestionsSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val localProcessing = hasText("Suggestions are processed on this device.", substring = true)
    private val downloadable = hasText("Add Gemini Nano for mood searches and summaries.")
    private fun exists(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    private fun until(condition: () -> Boolean) = compose.waitUntil(10_000, condition)
    private fun setContent(status: suspend () -> NanoStatus, download: suspend () -> NanoStatus = { NanoStatus.READY }) {
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface { LibrarySuggestionsModelStatusContent(status, download) } } }
    }
    private fun resumeAgain() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    @Test fun suggestionsSwitchDefaultsOffAndShowsModelSetupOnlyWhileOn() {
        var saved by mutableStateOf(ListeningSettings())
        compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface {
            SettingsPanel(saved, "Appearance & storage", false, {}, {}, { saved = it }, {}, {})
        } } }
        val toggle = compose.onNodeWithContentDescription("Library suggestions")
        toggle.performScrollTo().assertIsOff()
        compose.onAllNodes(localProcessing).assertCountEquals(0)
        toggle.performClick().assertIsOn()
        compose.runOnIdle { assertTrue(saved.librarySuggestions) }
        compose.onNode(localProcessing).assertExists()
        toggle.performClick().assertIsOff()
        compose.runOnIdle { assertFalse(saved.librarySuggestions) }
        compose.onAllNodes(localProcessing).assertCountEquals(0)
    }

    @Test fun downloadableModelIsOnlyDownloadedOnRequest() {
        val downloads = AtomicInteger(0)
        val started = AtomicBoolean(false)
        val finish = CompletableDeferred<Unit>()
        setContent(status = { if (downloads.get() == 0) NanoStatus.DOWNLOADABLE else NanoStatus.READY },
            download = { downloads.incrementAndGet(); started.set(true); finish.await(); NanoStatus.READY })
        until { exists(downloadable) }
        compose.runOnIdle { assertEquals("Nothing downloads on its own", 0, downloads.get()) }
        compose.onNodeWithText("Download model").performClick()
        until { exists(hasText("Downloading the on-device model…")) }
        compose.onAllNodesWithText("Download model").assertCountEquals(0)
        compose.runOnIdle { assertTrue(started.get()); finish.complete(Unit) }
        until { exists(hasText("Gemini Nano is ready for mood searches and summaries.")) }
        compose.onAllNodesWithText("Download model").assertCountEquals(0)
        compose.runOnIdle { assertEquals(1, downloads.get()) }
    }

    @Test fun returningToTheScreenRechecksTheModelWithoutDownloading() {
        val known = mutableStateOf(NanoStatus.DOWNLOADABLE)
        val downloads = AtomicInteger(0)
        setContent(status = { known.value }, download = { downloads.incrementAndGet(); NanoStatus.READY })
        until { exists(downloadable) }
        known.value = NanoStatus.UNAVAILABLE
        resumeAgain()
        until { exists(hasText("Basic suggestions only. Gemini Nano is unavailable.")) }
        compose.onAllNodesWithText("Download model").assertCountEquals(0)
        compose.runOnIdle { assertEquals(0, downloads.get()) }
    }

    @Test fun failedDownloadAndFailedCheckOfferExplicitRetries() {
        val attempts = AtomicInteger(0)
        val checkable = AtomicBoolean(false)
        setContent(status = { if (checkable.get()) NanoStatus.DOWNLOADABLE else throw IllegalStateException("offline") },
            download = { attempts.incrementAndGet(); NanoStatus.UNAVAILABLE })
        until { exists(hasText("Couldn't check the on-device model.")) }
        compose.onAllNodesWithText("Download model").assertCountEquals(0)
        checkable.set(true)
        compose.onNodeWithText("Check again").performClick()
        until { exists(downloadable) }
        compose.onNodeWithText("Download model").performClick()
        until { exists(hasText("The model didn't finish downloading.")) }
        compose.onAllNodes(downloadable).assertCountEquals(0)
        compose.onNodeWithText("Retry download").performClick()
        until { attempts.get() == 2 && exists(hasText("Retry download")) }
    }
}

/** The Library action and the sheet exist only while the switch is on, including after state restoration. */
class LibrarySuggestionsGateTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val books = listOf(Book(id = "gate-alpha", title = "Alpha Lantern", author = "Ada Reader"))

    @Test fun actionAndSheetStayHiddenWhenTheSwitchIsOffEvenAfterRestoration() {
        val restoration = StateRestorationTester(compose)
        var enabled by mutableStateOf(true)
        var playerOpen by mutableStateOf(false)
        restoration.setContent { AppTheme(ThemeMode.LIGHT) { Surface {
            LibraryScreen(books = books, follows = emptyList(), sort = LibrarySort.ADDED, onSort = {}, onBook = {}, onPlay = {},
                filter = "All", query = "", onClearQuery = {}, onShowAll = {}, onDiscover = {}, onUnfollow = {}, onBrowseFollow = {},
                onBrowseSeries = { _, _ -> }, onLibraryAction = { _, _ -> }, suggestionsEnabled = enabled, playerOpen = playerOpen)
        } } }
        compose.onNodeWithContentDescription("Suggestions").performClick()
        compose.onNodeWithContentDescription("Close suggestions").assertExists()
        enabled = false
        compose.onNodeWithContentDescription("Close suggestions").assertDoesNotExist()
        compose.onNodeWithContentDescription("Suggestions").assertDoesNotExist()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("Suggestions").assertDoesNotExist()
        enabled = true
        compose.onNodeWithContentDescription("Suggestions").assertExists()
        compose.onNodeWithContentDescription("Close suggestions").assertDoesNotExist()
        compose.onNodeWithContentDescription("Suggestions").performClick()
        compose.onNodeWithContentDescription("Close suggestions").assertExists()
        playerOpen = true
        compose.onNodeWithContentDescription("Close suggestions").assertDoesNotExist()
        playerOpen = false
        compose.onNodeWithContentDescription("Close suggestions").assertDoesNotExist()
    }
}
