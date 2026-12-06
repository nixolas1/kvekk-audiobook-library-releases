package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignComponent
import app.mybooks.downloads.*
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.Assume.assumeTrue

class DownloadWorkshopUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun cardControlsStayIndependentAndLibbyBarDoesNotResetBetweenPhases() {
        assumeTrue(compose.activity.packageName == "app.mybooks.workshopqa")
        val job = mutableStateOf(TransferJob("id", "A book for your next walk", "libby:preview", TransferKind.LIBBY,
            TransferStates.DOWNLOADING, progress = .5f, progressKnown = true, downloadedBytes = 500, totalBytes = 1000))
        var cancelled = false
        compose.setContent { DesignComponent(ThemeMode.LIGHT) {
            DownloadsScreen(listOf(job.value), emptyList(), onPlay = {}, onDiscover = {},
                onPause = { job.value = job.value.copy(state = TransferStates.PAUSED) },
                onResume = { job.value = job.value.copy(state = TransferStates.DOWNLOADING) },
                onCancel = { cancelled = true }, onSelection = { _, _ -> })
        } }
        fun progress(value: Float) = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo,
            ProgressBarRangeInfo(value, 0f..1f))).assertExists()
        progress(.125f)
        compose.onNodeWithContentDescription("Pause A book for your next walk").performClick()
        compose.onNodeWithContentDescription("Resume A book for your next walk").assertIsDisplayed().performClick()
        compose.runOnIdle { job.value = job.value.copy(state = TransferStates.PROCESSING,
            preparationStep = AudioPreparationStep.JOINING.name, progress = .5f) }
        compose.onNodeWithText("Joining audio parts", substring = true).assertIsDisplayed()
        progress(.375f)
        compose.runOnIdle { job.value = job.value.copy(preparationStep = AudioPreparationStep.VERIFYING.name, progress = 0f) }
        progress(.5f)
        compose.runOnIdle { job.value = job.value.copy(state = TransferStates.PUBLISHING, progress = 0f, progressKnown = false) }
        progress(.75f)
        compose.onNodeWithContentDescription("Download options for A book for your next walk").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertTrue(cancelled) }
    }
}
