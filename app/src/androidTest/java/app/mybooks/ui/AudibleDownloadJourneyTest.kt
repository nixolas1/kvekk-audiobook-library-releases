package app.mybooks.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.MainActivity
import app.mybooks.data.Book
import app.mybooks.data.LibrarySort
import app.mybooks.downloads.audible.NativeAudiblePreference
import app.mybooks.sources.auth.AndroidSecretStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Synthetic owned recording; invalid signing key fails locally before any provider request. */
class AudibleDownloadJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Test fun savedAudibleEnqueueClosesSheetAndReopensWithDownloadsRecovery(): Unit = runBlocking {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        if (app.welcome.state.value.pending) compose.onNodeWithText("Skip setup").performClick()
        val secretStore = AndroidSecretStore(app)
        val key = "audible.registration.v1"
        val priorSecret = secretStore.read(key)
        val priorSettings = app.preferences.state.value
        val preference = NativeAudiblePreference.get(app)
        val priorEnhanced = preference.enabled
        val book = Book(title = "Audible download journey fixture", author = "Fixture Author", sourceId = "audible.owned", sourceBookId = "B000000001")
        try {
            secretStore.write(key, JSONObject().put("market", "us").put("adp", "fixture").put("key", "invalid-fixture-key")
                .put("access", "fixture").put("refresh", "fixture").put("exp", Long.MAX_VALUE).toString())
            preference.setEnabled(false)
            app.preferences.update(priorSettings.copy(librarySort = LibrarySort.ADDED, folder = "content://fixture/tree/audio", folderName = "Fixture"))
            app.library.dao.save(book)
            compose.onNode(hasText("Library") and hasClickAction()).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(book.title).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(book.title).performClick()
            compose.onNodeWithContentDescription("Drag handle").assertIsDisplayed()
            compose.onAllNodes(hasText("Download M4B ·", substring = true) and hasClickAction()).onFirst().performScrollTo().performClick()
            if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(app,
                    android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                var allow: android.view.accessibility.AccessibilityNodeInfo? = null
                compose.waitUntil(10_000) {
                    allow = automation.rootInActiveWindow?.findAccessibilityNodeInfosByViewId(
                        "com.android.permissioncontroller:id/permission_allow_button")?.firstOrNull { it.isVisibleToUser }
                    allow != null
                }
                assertTrue(allow!!.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
            }
            compose.waitUntil(10_000) { app.transfers.jobs.value.any { it.source == "audible:B000000001.portable" } }
            compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Refresh book sources").fetchSemanticsNodes().isEmpty() }
            compose.onNode(hasText("Library") and hasClickAction()).assertIsSelected()
            compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Retry ${book.title}").fetchSemanticsNodes().isNotEmpty() }
            capture("audible-journey-downloads.png")
            // Leave Downloads, reopen the same saved recording, and use its recovery navigation.
            compose.onNode(hasText("Books") and hasClickAction()).performClick()
            compose.onNodeWithText(book.title).performClick()
            compose.onAllNodesWithText("Download failed. Open Downloads to retry.").onFirst().performScrollTo().assertIsDisplayed()
            capture("audible-journey-reopened.png")
            compose.onAllNodesWithText("Open Downloads").onFirst().performScrollTo().performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Refresh book sources").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithContentDescription("Retry ${book.title}").assertIsDisplayed()
        } finally {
            app.transfers.jobs.value.filter { it.source == "audible:B000000001.portable" }.forEach { app.transfers.cancel(it.id) }
            app.library.dao.removeBook(book)
            app.preferences.update(priorSettings)
            preference.setEnabled(priorEnhanced)
            if (priorSecret == null) secretStore.delete(key) else secretStore.write(key, priorSecret)
        }
    }
    private fun capture(name: String) {
        compose.waitForIdle()
        // Android window entrance animations run outside the Compose test clock.
        android.os.SystemClock.sleep(400)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(instrumentation.targetContext.cacheDir, name).outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        } finally { bitmap.recycle() }
    }
}
