package app.mybooks.sources.soulseek

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.mybooks.AudiobookApp
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.playback.PlaybackConnection
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.CatalogGroup
import app.mybooks.sources.SourceInfo
import app.mybooks.sources.catalogWorkKey
import app.mybooks.ui.AppTheme
import app.mybooks.ui.DiscoverDetail
import app.mybooks.ui.MyAudiobooks
import app.mybooks.ui.SourceOrderScreen
import app.mybooks.ui.sources.NativeSourceUi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Deterministic QA captures for Soulseek management, source order logo inset, and Book details card. */
class SoulseekDesignCaptureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp

    @Before fun guardQaPackage() {
        check(app.packageName == "app.mybooks.redesignqa")
        check(compose.activity.resources.configuration.fontScale == 1f)
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
    }

    private fun fakeAccount(
        signedIn: Boolean,
        connection: SoulseekConnectionState = SoulseekConnectionState.Disconnected,
        offer: SoulseekOffer? = null,
        discoveryEnabled: Boolean = false,
    ): SoulseekAccountUi = object : SoulseekAccountUi {
        override val accountState: StateFlow<SoulseekAccountState> = MutableStateFlow(
            if (signedIn) SoulseekAccountState(signedIn = true, username = "bookworm")
            else SoulseekAccountState(signedIn = false),
        )
        override val connectionState: StateFlow<SoulseekConnectionState> = MutableStateFlow(connection)
        override suspend fun signIn(username: String, password: String, host: String, port: Int) = Unit
        override fun disconnect() = Unit
        override fun offer(offerId: String): SoulseekOffer? = offer?.takeIf { it.id == offerId }
        override suspend fun acquire(offer: CatalogBook, targetBook: Book?): String = "noop"
        override fun isDiscoveryEnabled(): Boolean = discoveryEnabled
    }

    /** Mirrors App.kt's outer Scaffold padding wrapper so double-padding bugs fail immediately. */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun ManagementScaffold(theme: ThemeMode, ui: SoulseekNativeUi) {
        DesignComponent(theme) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text("Soulseek") },
                        modifier = Modifier.testTag("soulseek-test-topbar"),
                    )
                },
            ) { inner ->
                Column(Modifier.padding(inner).fillMaxSize()) {
                    ui.Management(inner, activeBookId = null, onPlay = {}, onDownload = {})
                }
            }
        }
    }

    private fun assertNoDoubleTopPadding() {
        val topBar = compose.onNodeWithTag("soulseek-test-topbar").fetchSemanticsNode().boundsInRoot
        val header = compose.onNodeWithTag("soulseek-management-header").fetchSemanticsNode().boundsInRoot
        val density = compose.activity.resources.displayMetrics.density
        val gapDp = (header.top - topBar.bottom) / density
        assertTrue("Expected single Scaffold padding (~12dp gap below TopAppBar), got ${gapDp}dp", gapDp in 4f..24f)
    }

    @Test fun managementSignedOutAndExpanded() {
        val ui = SoulseekNativeUi(app, app.soulseek.repository, testAccount = fakeAccount(signedIn = false))
        compose.setContent { ManagementScaffold(ThemeMode.LIGHT, ui) }
        val signIn = hasText("Sign in") and hasClickAction()
        DesignCapture.capture(
            compose,
            "soulseek-management-signed-out-light",
            signIn,
            "Soulseek management signed out (collapsed disclosures), light theme",
            ThemeMode.LIGHT,
            fixtureCase = "soulseek-management",
            captureScope = "component",
        )
        assertNoDoubleTopPadding()
        compose.onNodeWithText("Server settings").performClick()
        compose.onNodeWithText("About Soulseek accounts").performClick()
        DesignCapture.capture(
            compose,
            "soulseek-management-signed-out-expanded-light",
            hasText("Host"),
            "Soulseek management signed out (server settings and account info expanded), light theme",
            ThemeMode.LIGHT,
            fixtureCase = "soulseek-management",
            captureScope = "component",
        )
    }

    @Test fun managementSignedOutDark() {
        val ui = SoulseekNativeUi(app, app.soulseek.repository, testAccount = fakeAccount(signedIn = false))
        compose.setContent { ManagementScaffold(ThemeMode.DARK, ui) }
        DesignCapture.capture(
            compose,
            "soulseek-management-signed-out-dark",
            hasText("Sign in") and hasClickAction(),
            "Soulseek management signed out, dark theme",
            ThemeMode.DARK,
            fixtureCase = "soulseek-management",
            captureScope = "component",
        )
        assertNoDoubleTopPadding()
    }

    @Test fun managementSignedInLight() {
        val ui = SoulseekNativeUi(
            app,
            app.soulseek.repository,
            testAccount = fakeAccount(
                signedIn = true,
                connection = SoulseekConnectionState.Connected("bookworm", SoulseekServerConfig.DEFAULT_HOST),
                discoveryEnabled = true,
            ),
        )
        compose.setContent { ManagementScaffold(ThemeMode.LIGHT, ui) }
        DesignCapture.capture(
            compose,
            "soulseek-management-signed-in-light",
            hasText("Sign out") and hasClickAction(),
            "Soulseek management signed in and connected (discovery enabled), light theme",
            ThemeMode.LIGHT,
            fixtureCase = "soulseek-management",
            captureScope = "component",
        )
        assertNoDoubleTopPadding()
        compose.onNodeWithText("Check connection").assertIsDisplayed()
        compose.onNodeWithText("Turn on Soulseek in Sources", substring = true).assertDoesNotExist()
    }

    @Test fun managementSignedInDark() {
        val ui = SoulseekNativeUi(
            app,
            app.soulseek.repository,
            testAccount = fakeAccount(
                signedIn = true,
                connection = SoulseekConnectionState.Disconnected,
                discoveryEnabled = false,
            ),
        )
        compose.setContent { ManagementScaffold(ThemeMode.DARK, ui) }
        DesignCapture.capture(
            compose,
            "soulseek-management-signed-in-dark",
            hasText("Sign out") and hasClickAction(),
            "Soulseek management signed in (idle status, discovery off), dark theme",
            ThemeMode.DARK,
            fixtureCase = "soulseek-management",
            captureScope = "component",
        )
        assertNoDoubleTopPadding()
        compose.onNodeWithText("Check connection").assertIsDisplayed()
        compose.onNodeWithText("Turn on Soulseek in Sources", substring = true).assertIsDisplayed()
    }

    @Test fun bookDetailsWithSoulseekOfferDark() {
        val offerId = "sample-slsk-offer-1"
        val sampleOffer = SoulseekOffer(
            id = offerId,
            username = "bookpeer",
            folderPath = "@@share/Audiobooks/Frank Herbert - Dune",
            folderLabel = "Frank Herbert - Dune",
            inferredTitle = "Sample · Dune",
            inferredAuthor = "Frank Herbert",
            format = "M4B",
            bitrateKbps = 64,
            totalBytes = 420_000_000L,
            totalDurationMs = 75_600_000L,
            slotAvailable = true,
            uploadSpeedBytesPerSec = 1_500_000L,
            queueLength = 0,
            files = listOf(
                SoulseekRemoteFile(
                    remotePath = "@@share\\Audiobooks\\Frank Herbert - Dune\\Dune.m4b",
                    fileName = "Dune.m4b",
                    sizeBytes = 420_000_000L,
                    bitrateKbps = 64,
                    durationSeconds = 75_600,
                ),
            ),
        )
        val catalogOffer = sampleOffer.toCatalogBook()
        val fakeUi = SoulseekNativeUi(
            app,
            app.soulseek.repository,
            testAccount = fakeAccount(signedIn = true, offer = sampleOffer),
        )
        @Suppress("UNCHECKED_CAST")
        val bindings = app.nativeSourceUi as MutableMap<String, NativeSourceUi>
        val previous = requireNotNull(bindings.put(SoulseekSource.ID, fakeUi))
        lateinit var playback: PlaybackConnection
        compose.runOnUiThread { playback = PlaybackConnection(app) }
        val books = runBlocking { app.library.dao.allBooks() }
        val sources = app.sources.sources.value
        val previousTheme = app.preferences.state.value.theme
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.DARK))
        app.welcome.finish(skipped = true)
        try {
            compose.setContent {
                AppTheme(ThemeMode.DARK) {
                    MyAudiobooks(app, playback)
                    DiscoverDetail(
                        app,
                        CatalogGroup(catalogWorkKey(catalogOffer), catalogOffer, listOf(catalogOffer)),
                        sources,
                        books,
                        emptyList(),
                        {},
                        {},
                        {},
                        {},
                        {},
                        {},
                        {},
                    )
                }
            }
            val download = hasText("Download") and hasClickAction()
            DesignCapture.awaitDisplayed(compose, download)
            compose.onNodeWithText("Soulseek").performScrollTo()
            compose.onNodeWithText("Ready now", substring = true).assertIsDisplayed()
            compose.onNodeWithText("bookpeer", substring = true).assertDoesNotExist()
            DesignCapture.capture(
                compose,
                "soulseek-book-detail-dark",
                download,
                "Actual native Book details with synthetic Soulseek recording card (M4B · 64 kbps · Ready now), dark theme",
                ThemeMode.DARK,
                fixtureCase = "soulseek-book-detail",
                captureScope = "full-screen",
            )
        } finally {
            runCatching { DesignCapture.pressBack() }
            bindings[SoulseekSource.ID] = previous
            app.preferences.update(app.preferences.state.value.copy(theme = previousTheme))
            compose.runOnUiThread { playback.release() }
        }
    }

    @Test fun sourceOrderIncludesSoulseekWithCleanLogoInset() {
        val sources = listOf(
            SourceInfo("audible", "Audible", "", false),
            SourceInfo("audiobookbay", "AudiobookBay", "", false),
            SourceInfo(SoulseekSource.ID, SoulseekSource.NAME, SoulseekSource.DESCRIPTION, false),
            SourceInfo("librofm", "Libro.fm", "", false),
        )
        compose.setContent {
            DesignComponent(ThemeMode.LIGHT) {
                SourceOrderScreen(sources, emptyList(), {}, {}, {})
            }
        }
        val row = compose.onNodeWithTag("source-order-row-soulseek", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val logo = compose.onNodeWithTag("source-order-logo-soulseek", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val label = compose.onNodeWithTag("source-order-label-soulseek", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val density = compose.activity.resources.displayMetrics.density
        assertTrue("Soulseek logo inset must be at least 20dp", logo.left - row.left >= 20f * density - 1f)
        assertTrue("Soulseek label stays clear of logo", label.left - logo.right >= 12f * density - 1f)
        DesignCapture.capture(
            compose,
            "soulseek-source-order-light",
            hasText("Soulseek"),
            "Source order rows showing Soulseek custom monochrome vector icon and inset geometry, light theme",
            ThemeMode.LIGHT,
            fixtureCase = "soulseek-source-order",
            captureScope = "component",
        )
    }

    @Test fun actualSourcesScreenShowsSoulseekRow() {
        lateinit var playback: PlaybackConnection
        compose.runOnUiThread { playback = PlaybackConnection(app) }
        val previousTheme = app.preferences.state.value.theme
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.DARK))
        try {
            DesignCapture.launchListener(compose, app, playback)
            DesignCapture.openProfileSection(compose, "Sources")
            DesignCapture.awaitDisplayed(compose, hasText("Audiobook sources"))
            compose.onNodeWithText("Soulseek").performScrollTo()
            DesignCapture.capture(
                compose,
                "soulseek-sources-screen-dark",
                hasText("Soulseek"),
                "Actual full-app Sources screen scrolled to Soulseek row, dark theme",
                ThemeMode.DARK,
                fixtureCase = "soulseek-sources-screen",
                captureScope = "full-screen",
            )
            compose.onNodeWithText("Soulseek").performClick()
            DesignCapture.capture(
                compose,
                "soulseek-sources-sheet-dark",
                hasText("Manage Soulseek"),
                "Actual full-app Sources screen with Soulseek detail sheet open, dark theme",
                ThemeMode.DARK,
                fixtureCase = "soulseek-sources-screen",
                captureScope = "full-screen",
            )
        } finally {
            runCatching { DesignCapture.pressBack() }
            app.preferences.update(app.preferences.state.value.copy(theme = previousTheme))
            compose.runOnUiThread { playback.release() }
        }
    }
}
