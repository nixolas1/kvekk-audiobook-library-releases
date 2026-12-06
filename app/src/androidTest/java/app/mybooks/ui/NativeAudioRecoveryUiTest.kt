package app.mybooks.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.ThemeMode
import app.mybooks.downloads.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Sanitized invented failure only; no account or network calls. */
class NativeAudioRecoveryUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun persistedDownloadDenialShowsStageAndOffersRetryWithoutReauthentication() {
        val context = compose.activity
        assumeTrue(context.packageName == "app.mybooks.redesignqa" || context.packageName.endsWith(".discoveryqa"))
        val file = File(context.cacheDir, "native-recovery-ui.json")
        val message = "The enhanced audio file could not be downloaded (HTTP 403). The audio server rejected the download link. Retry to request a fresh link."
        val record = JobRecord("11111111-1111-1111-1111-111111111111", "Protected audio recovery check", "audible:B000000ABC", TransferKind.AAXC, 1)
        record.state = TransferStates.FAILED; record.error = message
        record.downloadedBytes = 123456; record.totalBytes = 1000000
        JobStore(file).save(listOf(record))
        val restored = JobStore(file).load().single().toJob()
        var resumed: String? = null
        try {
            assertEquals(message, restored.error); assertEquals(123456L, restored.downloadedBytes)
            compose.setContent { AppTheme(ThemeMode.DARK) {
                Surface(Modifier.fillMaxSize()) { Box(Modifier.safeDrawingPadding()) {
                    DownloadsScreen(listOf(restored), emptyList(), {}, {}, {}, { resumed = it }, {}, { _, _ -> })
                } }
            } }
            compose.onNodeWithText(message).assertIsDisplayed()
            compose.onNodeWithText("Reconnect", substring = true).assertDoesNotExist()
            compose.onNodeWithContentDescription("Retry Protected audio recovery check").performClick()
            compose.runOnIdle { assertEquals(record.id, resumed) }
            compose.waitForIdle()
            val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            File(context.getExternalFilesDir(null), "native-audio-recovery.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        } finally { file.delete() }
    }
}
