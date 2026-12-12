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
import app.mybooks.design.DesignCapture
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
        val offer = CatalogBook(source, if (source == "kobo") "owned-revision" else "book-qa-existing", "Sample existing work", "Sample Author",
            sourceUrl = if (source == "downpour") "https://www.downpour.com/products/book-qa-existing" else null,
            priceLabel = if (source == "downpour") "USD 19.99" else null)
        val existing = Book(id = "fixture-existing-import", title = offer.title, author = offer.author,
            tracks = listOf(AudioTrack("file:///fixture-existing.m4b", "fixture-existing.m4b", durationMs = 60_000)),
            positionMs = 1_000, sourceId = "local")
        val originalSelection = app.sources.sources.value.filter { app.sources.discoveryEnabled(it.id) }.map { it.id }.toSet()
        try {
        app.sources.selectDiscoverySources(originalSelection + source)
        compose.setContent { CompositionLocalProvider(
            LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(listOf(offer), emptyMap(), 0) },
            LocalDetailRecordingLoader provides { it },
        ) {
            DesignComponent(ThemeMode.LIGHT) {
                DiscoverDetail(app, groupCatalog(listOf(offer)).single(), listOf(SourceInfo(source, source, "", true)),
                    listOf(existing), emptyList(), {}, onSave = {}, onFollow = {}, onDownload = {}, onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {})
            }
        } }
        compose.onNodeWithText("Continue listening").assertIsDisplayed()
        if (source == "downpour") {
            compose.waitUntil(10_000) { compose.onAllNodesWithTag(detailSourceCardTag("downpour")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(detailSourceCardTag("downpour")).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("USD 19.99").assertIsDisplayed()
            DesignCapture.capture(compose, "catalog-downpour-existing-audio", hasText("USD 19.99"),
                "Synthetic catalog detail with imported audio and Downpour offer", ThemeMode.LIGHT, "catalog-existing-record")
        }
        try {
            compose.onAllNodesWithText(if (source == "downpour") "Audio is on this device" else "Audio is already on this device.").assertCountEquals(1)
        } catch (failure: AssertionError) {
            val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true)
            val tree = roots.fetchSemanticsNodes().indices.joinToString("\n") { roots[it].printToString() }
            throw AssertionError(failure.message + "\n" + tree, failure)
        }
        if (source == "downpour") {
            compose.onAllNodesWithText("Check library").assertCountEquals(1)
            compose.onNodeWithText("Open edition on Downpour").assertDoesNotExist()
        }
        compose.onNodeWithText("Download").assertDoesNotExist()
        compose.onNodeWithText("Download from Kobo").assertDoesNotExist()
        compose.onNodeWithText("Download owned Kobo edition").assertDoesNotExist()
        compose.onNodeWithText("Download audio").assertDoesNotExist()
        } finally {
            app.sources.selectDiscoverySources(originalSelection)
        }
    }
}
