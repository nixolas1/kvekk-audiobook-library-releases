package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignComponent
import app.mybooks.sources.SourceAccount
import app.mybooks.sources.SourceInfo
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Public-shelf capability must never offer a password form, including stale account state. */
class GoodreadsSourceActionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Before fun isolatedPackageOnly() {
        check(InstrumentationRegistry.getInstrumentation().targetContext.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa"))
    }
    @Test fun publicShelvesOpenWithoutPasswordLogin() {
        var imports = 0
        var logins = 0
        compose.setContent { DesignComponent(ThemeMode.DARK) {
            SourcesScreen(listOf(SourceInfo("goodreads", "Goodreads", "Book metadata", false)), listOf(SourceAccount("goodreads", false)),
                nativeUi = emptyMap(), sourceKinds = emptyMap(), onManage = {}, canChooseLibbyLibrary = false,
                onChooseLibbyLibrary = {}, onSignIn = { logins++ }, onSignOut = {}, onSyncAudible = {},
                publicLibrarySources = setOf("goodreads"), onPublicLibrary = { imports++ },
                onMarketplace = {}, onInstall = {}, onRemove = {})
        } }
        compose.onNodeWithText("Import shelves").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, imports); assertEquals(0, logins) }
        compose.onNodeWithText("Goodreads").performClick()
        compose.onNodeWithText("Sign in").assertDoesNotExist()
        compose.onNodeWithText("Import public shelves").performClick()
        compose.runOnIdle { assertEquals(2, imports); assertEquals(0, logins) }
    }
}
