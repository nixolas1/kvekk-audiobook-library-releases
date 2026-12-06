package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.downloads.*
import app.mybooks.playback.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Review fixtures for actual download rows and chapter sheet, with no live transfer/playback. */
class TransferChapterReviewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Before fun isolated() {
        check(compose.activity.packageName == "app.mybooks.dialqa")
        compose.runOnUiThread { compose.activity.enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)) }
    }
    @Test fun downloadAtFifteenPercent() {
        val job = TransferJob("sample-transfer", "Sample · The Lantern Library", "https://fixture.invalid/audio.m4b",
            TransferKind.HTTP, TransferStates.DOWNLOADING, progress = .15f, downloadedBytes = 15_000_000,
            totalBytes = 100_000_000, estimatedRemainingSeconds = 280, progressKnown = true)
        compose.setContent { DesignComponent(ThemeMode.DARK) {
            Column {
                Text("Sample transfer · Library Downloads filter")
                DownloadsScreen(listOf(job), emptyList(), {}, {}, {}, {}, {}, { _, _ -> })
            }
        } }
        compose.onNode(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(.15f, 0f..1f))).assertExists()
        DesignCapture.capture(compose, "download-fifteen-percent-dark", hasText("Downloading"),
            "Actual DownloadsScreen, synthetic 15 percent HTTP transfer, no network or real library changes", ThemeMode.DARK,
            "transfer-chapter-review", "component")
    }
    @Test fun chapterNamesAreReadable() {
        val chapters = (1..8).map { AudioChapter("Worth the Candle Through Adversity Book 1 - %02d".format(it), 0,
            (it - 1) * 1_500_000L, it * 1_500_000L) }
        compose.setContent { DesignComponent(ThemeMode.DARK) {
            ChapterSheet(chapterRows(ChapterNumbering().project(chapters), listOf(12_000_000L)), 0, true, {}, onSelect = {})
        } }
        compose.onNodeWithText("Chapter 1").assertIsDisplayed()
        compose.onNodeWithText(chapters.first().title).assertDoesNotExist()
        DesignCapture.capture(compose, "chapters-readable-dark", hasText("Chapter 1"),
            "Actual ChapterSheet; repeated filename-style title fixture displayed as Chapter N with original timing retained",
            ThemeMode.DARK, "transfer-chapter-review", "full-screen")
    }
}
