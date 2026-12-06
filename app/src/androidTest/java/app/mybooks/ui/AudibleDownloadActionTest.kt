package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.downloads.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class AudibleDownloadActionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Before fun isolatedOnly() { assumeTrue(InstrumentationRegistry.getInstrumentation().targetContext.packageName == "app.mybooks.redesignqa") }
    private fun capture(name: String, readyText: String, theme: ThemeMode) = DesignCapture.capture(
        compose, name, hasText(readyText), readyText, theme, captureScope = "component")
    @Test fun preferredSizePreparingAndReopenedLiveDownload() {
        val preparing = mutableStateOf(false)
        val job = mutableStateOf<TransferJob?>(null)
        var downloads = 0
        var requested = 0
        compose.setContent { DesignComponent(ThemeMode.LIGHT) {
            Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("The Very Long Audiobook Title: An Unabridged Recording", style = MaterialTheme.typography.headlineSmall)
                AudibleDownloadAction(true, false, 567_000_000, preparing.value, job.value,
                    { requested++; preparing.value = true }, { downloads++ }, {}, portableBytes = 567_000_000)
            }
        } }
        compose.onNodeWithText("Download HQ · 541 MB").assertIsDisplayed()
        compose.onNodeWithText("Download M4B · 541 MB").assertIsDisplayed()
        compose.onNodeWithText("Estimated download:", substring = true).assertDoesNotExist()
        capture("audible-download-reported-sizes.png", "Download HQ · 541 MB", ThemeMode.LIGHT)
        compose.onNode(hasText("Download HQ · 541 MB") and hasClickAction()).performClick()
        compose.onNodeWithText("Preparing download…").assertIsDisplayed()
        compose.onNodeWithText("Download HQ · 541 MB").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(1, requested) }
        capture("audible-download-preparing.png", "Preparing download…", ThemeMode.LIGHT)
        compose.runOnIdle { preparing.value = false; job.value = TransferJob("new", "Book", "audible:B000000001", TransferKind.AAXC, TransferStates.DOWNLOADING, progress = .42f, totalBytes = 567_000_000) }
        compose.onNodeWithText("Downloading · 42%").assertIsDisplayed()
        compose.onNodeWithText("Download from Audible").assertDoesNotExist()
        capture("audible-download-progress.png", "Downloading · 42%", ThemeMode.LIGHT)
        compose.onNodeWithText("Open Downloads").performClick()
        compose.runOnIdle { assertEquals(1, downloads) }
    }
    @Test fun equalSizesStillOfferDistinctExplicitChoices() {
        val choices = mutableListOf<Boolean>()
        compose.setContent { DesignComponent(ThemeMode.LIGHT) {
            Column(Modifier.fillMaxWidth().padding(24.dp)) {
                AudibleDownloadAction(true, false, 567_000_000, false, null, {}, {}, {},
                    portableBytes = 567_000_000, onChoose = { choices += it })
            }
        } }
        compose.onNodeWithText("Download HQ · 541 MB").performClick()
        compose.onNodeWithText("Download M4B · 541 MB").performClick()
        compose.runOnIdle { assertEquals(listOf(true, false), choices) }
        compose.onNodeWithText("Preferred").assertDoesNotExist()
        compose.onNodeWithText("541 MB").assertDoesNotExist()
        compose.onNodeWithText("Protected audio. Plays only in Kvekk.").assertDoesNotExist()
        compose.onNodeWithText("About file types and DRM").performClick()
        compose.onNodeWithText("HQ is protected audio", substring = true).assertIsDisplayed()
        compose.onNodeWithText("M4B is an exportable file", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Got it").performClick()
        compose.onNodeWithText("File types and DRM").assertDoesNotExist()
        capture("audible-download-equal-sizes.png", "Download HQ · 541 MB", ThemeMode.LIGHT)
    }

    @Test fun loadingUnknownAndUnavailableSizesStayExplicit() {
        val loading = mutableStateOf(true)
        val available = mutableStateOf<Boolean?>(null)
        var retries = 0
        compose.setContent { DesignComponent(ThemeMode.DARK) {
            Column(Modifier.fillMaxWidth().padding(24.dp)) {
                AudibleDownloadAction(false, loading.value, null, false, null, {}, {}, { retries++ },
                    enhancedAvailable = available.value)
            }
        } }
        compose.onNodeWithText("Download M4B · Checking size…").assertIsDisplayed()
        compose.runOnIdle { loading.value = false }
        compose.onNodeWithText("Download M4B · Size unavailable").assertIsEnabled()
        compose.onNodeWithText("Download HQ · Size unavailable").assertIsEnabled()
        compose.onNodeWithText("Check sizes again").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, retries); available.value = false }
        compose.onNodeWithText("Download HQ · Size unavailable").assertIsNotEnabled()
        compose.onNodeWithText("Download M4B · Size unavailable").assertIsEnabled()
        capture("audible-download-unknown.png", "Download M4B · Size unavailable", ThemeMode.DARK)
    }

    @Test fun failedDownloadOffersRecoveryAndAlternateFormat() {
        val failed = TransferJob("failed", "Book", "audible:B000000001.portable", TransferKind.AAXC, TransferStates.FAILED)
        compose.setContent { DesignComponent(ThemeMode.DARK) {
            Column(Modifier.fillMaxWidth().padding(24.dp)) {
                AudibleDownloadAction(false, false, null, false, failed, {}, {}, {})
            }
        } }
        compose.onNodeWithText("Download failed. Open Downloads to retry.").assertIsDisplayed()
        compose.onNodeWithText("Open Downloads").assertIsDisplayed()
        compose.onNodeWithText("Download M4B · Size unavailable").assertIsEnabled()
        capture("audible-download-failed.png", "Download failed. Open Downloads to retry.", ThemeMode.DARK)
    }
}
