package app.mybooks.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.mybooks.data.Book
import app.mybooks.sources.SourceInfo
import app.mybooks.ui.sources.NativeSourceUi
import app.mybooks.ui.sources.SourceCardPresentation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A second native provider renders management state without adding an ID branch to SourcesScreen. */
@RunWith(AndroidJUnit4::class)
class NativeSourceUiTest {
    @get:Rule val compose = createComposeRule()
    @Test fun nativeCardUsesProviderPresentationAndRoutesItsOwnIdentity() {
        val connected = mutableStateOf(false)
        var managed: String? = null
        val provider = object : NativeSourceUi {
            override val sourceId = "fixture.personal"
            override val title = "Fixture server"
            @Composable override fun card() = SourceCardPresentation(Icons.Rounded.Extension,
                "Provider supplied description", "Personal fixture", if (connected.value) "Connected" else "Not connected",
                if (connected.value) "Manage" else "Connect")
            @Composable override fun Management(padding: PaddingValues, activeBookId: String?, onPlay: (Book) -> Unit, onDownload: (Book) -> Unit) {}
        }
        compose.setContent {
            SourcesScreen(listOf(SourceInfo(provider.sourceId, provider.title, "Fallback must not appear", true)), emptyList(),
                nativeUi = mapOf(provider.sourceId to provider), sourceKinds = emptyMap(), onManage = { managed = it },
                canChooseLibbyLibrary = false, onChooseLibbyLibrary = {}, onSignIn = {}, onSignOut = {}, onSyncAudible = {},
                publicLibrarySources = emptySet(), onPublicLibrary = {}, onMarketplace = {}, onInstall = {}, onRemove = {})
        }
        compose.onNodeWithText("Not connected").assertIsDisplayed()
        compose.onNodeWithText(provider.title).performClick()
        compose.onNodeWithText("Provider supplied description").assertIsDisplayed()
        compose.onNodeWithText("Connect").performClick()
        compose.runOnIdle { assertEquals(provider.sourceId, managed); connected.value = true }
        compose.onNodeWithText("Connected").assertIsDisplayed()
        compose.onNodeWithText(provider.title).performClick()
        compose.onNodeWithText("Manage").performClick()
        compose.runOnIdle { assertEquals(provider.sourceId, managed) }
    }
}
