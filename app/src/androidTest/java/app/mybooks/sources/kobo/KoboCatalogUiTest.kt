package app.mybooks.sources.kobo

import androidx.activity.ComponentActivity
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignComponent
import app.mybooks.design.DesignCapture
import app.mybooks.sources.*
import app.mybooks.ui.sources.KoboNativeUi
import app.mybooks.ui.sources.KoboAccountUi
import app.mybooks.ui.sources.KoboAccountPanel
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Constructed public metadata fixture; browser actions are captured, never signed in or purchased. */
class KoboCatalogUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun exploreFallbackAddsOnlyDetailsWithoutAudio() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        val product = "https://www.kobo.com/NO/en/audiobook/qa-sample-edition"
        val opened = mutableListOf<String>()
        val imported = mutableListOf<CatalogBook>()
        val source = KoboSource(HttpFetcher { _, _ -> FetchResult(200,
            "<h1>Sample · Kobo recording</h1><a href='/author/sample'>Sample Author</a><p>4.2 Hours</p>") })
        val provider = KoboNativeUi(source) { imported += it }
        val uri = object : UriHandler { override fun openUri(uri: String) { opened += uri } }
        compose.setContent { CompositionLocalProvider(LocalUriHandler provides uri) {
            DesignComponent(ThemeMode.DARK) { androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) { provider.SearchFailure("Automatic Noodle") } }
        } }
        compose.onNodeWithText("Search Kobo in browser").performClick()
        compose.runOnIdle { assertEquals(KoboSource.searchUrl("Automatic Noodle"), opened.single()) }
        compose.onNodeWithText("Kobo audiobook product link").performTextInput(product)
        compose.onNodeWithText("Look up edition").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Sample · Kobo recording").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Add book details to library").performScrollTo().performClick()
        compose.waitUntil(10_000) { imported.isNotEmpty() }
        assertNull(imported.single().audioUrl)
        assertNull(imported.single().audioKind)
        assertEquals(product, imported.single().sourceUrl)
        compose.onNodeWithText("Download to Kvekk").assertDoesNotExist()
    }
    @Test fun accountSetupKeepsDownloadJourneyFreeOfManualExportControls() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        val signedOut = object : KoboAccountUi {
            override fun isSignedIn() = false
            override suspend fun beginActivation(): KoboAccountUi.Activation = error("Not started in this fixture")
            override suspend fun pollActivation() = false
            override suspend fun library() = emptyList<KoboBackupBook>()
            override fun disconnect() = Unit
        }
        val provider = KoboNativeUi(KoboSource(), signedOut) {}
        compose.setContent { DesignComponent(ThemeMode.DARK) { provider.Management(PaddingValues(), null, {}, {}) } }
        compose.onNodeWithText("Connect Kobo account").assertIsDisplayed()
        compose.onNodeWithText("Other backup options").assertDoesNotExist()
        compose.onNodeWithText("Choose Kobo library export").assertDoesNotExist()
        compose.onNodeWithText("Use a delivery link instead").assertDoesNotExist()
        DesignCapture.capture(compose, "kobo-account-management-dark", hasText("Connect Kobo account"),
            "Simplified Kobo account management signed out; no export or manual delivery route", ThemeMode.DARK, "kobo-account-management")
    }

    @Test fun fixtureActivationSyncAndDisconnectKeepDownloadUnavailableWithoutRepository() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        var signedIn = false
        val fake = object : KoboAccountUi {
            override fun isSignedIn() = signedIn
            override suspend fun beginActivation() = KoboAccountUi.Activation("FIXTURE-NOT-ACTIVE", "https://www.kobo.com/activate")
            override suspend fun pollActivation(): Boolean { signedIn = true; return true }
            override suspend fun library() = listOf(KoboBackupBook("fixture-book", "Sample owned audiobook", "Sample Author", "https://storedownloads.kobo.com/sample?token=fixture"))
            override fun disconnect() { signedIn = false }
        }
        val opened = mutableListOf<String>()
        compose.setContent { CompositionLocalProvider(LocalUriHandler provides object : UriHandler {
            override fun openUri(uri: String) { opened += uri }
        }) { DesignComponent(ThemeMode.DARK) { KoboAccountPanel(fake) } } }
        compose.onNodeWithText("Connect Kobo account").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Open Kobo sign-in").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Open Kobo sign-in").performClick()
        compose.runOnIdle { assertEquals("https://www.kobo.com/activate", opened.single()) }
        compose.onNodeWithText("Check Kobo connection").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Sample owned audiobook").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Sample owned audiobook").assertIsDisplayed()
        compose.onNodeWithText("Download audio").assertIsNotEnabled()
        DesignCapture.capture(compose, "kobo-account-selected-fixture-dark", hasText("Download audio"),
            "Constructed signed-in fixture, sample owned audiobook, no real account", ThemeMode.DARK, "kobo-account-selected-fixture")
        compose.onNodeWithText("Disconnect Kobo account").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Connect Kobo account").fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { assertFalse(signedIn) }
    }

}
