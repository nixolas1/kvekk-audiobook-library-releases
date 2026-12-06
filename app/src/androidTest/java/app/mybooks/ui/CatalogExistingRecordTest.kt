package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignComponent
import app.mybooks.sources.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** A catalog work's existing playable record governs native acquisition as well as its Play action. */
class CatalogExistingRecordTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun koboCatalogUsesExistingImportedAudioInsteadOfOfferingDuplicateDownload() = verify("kobo")
    @Test fun downpourCatalogUsesExistingImportedAudioInsteadOfOfferingReplacementDownload() = verify("downpour")

    private fun verify(source: String) {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val offer = CatalogBook(source, if (source == "kobo") "owned-revision" else "book-qa-existing", "Sample existing work", "Sample Author")
        val existing = Book(id = "fixture-existing-import", title = offer.title, author = offer.author,
            tracks = listOf(AudioTrack("file:///fixture-existing.m4b", "fixture-existing.m4b", durationMs = 60_000)),
            positionMs = 1_000, sourceId = "local")
        compose.setContent { CompositionLocalProvider(LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(emptyList(), emptyMap(), 0) }) {
            DesignComponent(ThemeMode.LIGHT) {
                DiscoverDetail(app, groupCatalog(listOf(offer)).single(), listOf(SourceInfo(source, source, "", true)),
                    listOf(existing), emptyList(), {}, onSave = {}, onFollow = {}, onDownload = {}, onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {})
            }
        } }
        compose.onNodeWithText("Continue listening").assertIsDisplayed()
        compose.onNodeWithText("Audio is already on this device.").assertExists()
        compose.onNodeWithText("Download from Kobo").assertDoesNotExist()
        compose.onNodeWithText("Download owned Kobo edition").assertDoesNotExist()
        compose.onNodeWithText("Download audio").assertDoesNotExist()
    }
}
