package app.mybooks.sources.downpour

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignComponent
import app.mybooks.sources.*
import app.mybooks.ui.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Checks the actual native adapter inside common detail composition, not just its isolated dialog. */
class DownpourCatalogContextTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val sample = CatalogBook("downpour", "book-qa-context", "Sample · Catalog context", "Sample Author")

    @Test fun selectedNativeAcquisitionIsVisibleBeforeSourceComparisonsAndNotDuplicated() {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        compose.setContent { CompositionLocalProvider(LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(emptyList(), emptyMap(), 0) }) {
            DesignComponent(ThemeMode.LIGHT) {
                DiscoverDetail(app, groupCatalog(listOf(sample)).single(), listOf(SourceInfo("downpour", "Downpour", "", true)),
                    emptyList(), emptyList(), {}, onSave = {}, onFollow = {}, onDownload = {}, onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {})
            }
        } }
        compose.onAllNodesWithText("Open edition on Downpour").assertCountEquals(1)
        compose.onNodeWithText("Open edition on Downpour").assertIsDisplayed()
        val primary = compose.onNodeWithText("Open edition on Downpour").fetchSemanticsNode().boundsInRoot
        val comparisons = compose.onNodeWithText("Sources").fetchSemanticsNode().boundsInRoot
        assertTrue("The selected recording's native acquisition precedes source comparisons", primary.bottom <= comparisons.top)
        compose.onNodeWithText("Download audio").assertDoesNotExist()
    }

    @Test fun sourceComparisonUsesProvidedNonAudibleAcquisitionInsteadOfGenericDownload() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        var acquisitions = 0
        compose.setContent { DesignComponent(ThemeMode.LIGHT) {
            BookDetailSourceCard(sample, sample, "Downpour", false, false, DownpourSource.productUrl(sample.id), "Download from Downpour",
                onMoreResults = {}, onNarrator = {}, onCheckLibrary = {}, onSignIn = {}, onAcquire = { fail("Generic transfer must not start") }, onOpenSource = {},
                downloadAction = { androidx.compose.material3.Button(onClick = { acquisitions++ }) { androidx.compose.material3.Text("Native acquisition") } })
        } }
        compose.onNodeWithText("Download audio").assertDoesNotExist()
        compose.onNodeWithText("Native acquisition").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, acquisitions) }
    }
}
