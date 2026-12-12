@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.mybooks.ui

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Person
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.mybooks.AudiobookApp
import app.mybooks.R
import app.mybooks.data.ThemeMode
import app.mybooks.data.Book
import app.mybooks.data.AudioTrack
import app.mybooks.downloads.TransferJob
import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.TransferStates
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.downloads.kobo.KoboBackup
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.downpour.*
import app.mybooks.sources.kobo.*
import app.mybooks.ui.sources.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Rendered native full-window fixtures. Every screen explicitly labels constructed data. */
class KoboDownpourGalleryCaptureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private class FakeKobo(private val connected: Boolean, private val fail: Boolean = false) : KoboAccountUi {
        override fun isSignedIn() = connected
        override suspend fun beginActivation() = KoboAccountUi.Activation("000000", "https://www.kobo.com/activate")
        override suspend fun pollActivation() = false
        override suspend fun library(): List<KoboBackupBook> { if (fail) error("Constructed failure"); return emptyList() }
        override fun disconnect() = Unit
    }

    @Composable private fun Shell(title: String, content: @Composable () -> Unit) {
        Scaffold(topBar = { TopAppBar(title = { Text(title) }) }, bottomBar = {
            NavigationBar { listOf("Library", "Discover", "Profile").forEach { label ->
                NavigationBarItem(selected = label == "Profile", onClick = {}, icon = { Icon(when (label) { "Library" -> Icons.AutoMirrored.Rounded.MenuBook; "Discover" -> Icons.Rounded.Explore; else -> Icons.Rounded.Person }, null) }, label = { Text(label) })
            } }
        }) { padding -> Column(Modifier.fillMaxSize().padding(padding)) {
            Text("Sample data · no live account or download", Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall)
            content()
        } }
    }
    private fun kobo(fake: KoboAccountUi) {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        val provider = KoboNativeUi(KoboSource(), testAccount = fake) {}
        compose.setContent { DesignComponent(ThemeMode.LIGHT) { Shell("Kobo") { provider.Management(PaddingValues(), null, {}, {}) } } }
    }
    private fun capture(name: String, text: String, description: String) = DesignCapture.capture(compose, name, hasText(text),
        "Full native window fixture. $description. Sample data is labeled on screen; no live account or transfer.", ThemeMode.LIGHT, "kobo-downpour-gallery-fixture")

    @Test fun koboSignedOut() {
        kobo(FakeKobo(false))
        capture("gallery-kobo-signed-out", "Connect Kobo account", "Kobo signed out")
    }
    @Test fun koboPendingActivation() {
        kobo(FakeKobo(false))
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Connect Kobo account").assertIsEnabled() }.isSuccess }
        compose.onNodeWithText("Connect Kobo account").performClick()
        capture("gallery-kobo-pending", "Open Kobo sign-in", "Kobo activation pending with inactive sample code 000000")
    }
    @Test fun koboConnectedEmpty() {
        kobo(FakeKobo(true))
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Sync Kobo library").assertIsEnabled() }.isSuccess }
        compose.onNodeWithText("Sync Kobo library").performClick()
        capture("gallery-kobo-empty", "No supported audiobooks found. You can still listen in Kobo.", "Kobo connected with no supported recordings")
    }
    @Test fun koboConnectedError() {
        kobo(FakeKobo(true, fail = true))
        capture("gallery-kobo-sync-error", "Could not load Kobo audiobooks. Sync to try again, or reconnect if authorization expired.", "Kobo account library request failed")
    }

    private fun downpour(state: String, audioOnDevice: Boolean = false) {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val book = CatalogBook("downpour", "book-gallery-sample", "Sample audiobook", "Sample Author", isbn = "9781250395627", priceLabel = "USD 19.99")
        var clock = 1000L
        val repository = DownpourDownloads(app.library, clock = { clock })
        val session = requireNotNull(repository.access.beginAutomaticCheck(book))
        val action = when (state) {
            "eligible" -> "<button>Download full audiobook</button>"
            "app-only" -> "<p>This Title is App Exclusive</p><button>Play</button>"
            else -> ""
        }
        val html = if (state == "empty") "<section class='shopify-section--my-library' data-kvekk-library-settled='true'><div><h5>Your library is empty.</h5><p>Find your next favorite book in the store!</p></div></section>" else if (state == "signed-out") "<section class='shopify-section--my-library'><div class='empty-state'><h5>You must be signed in to access your library</h5></div></section>" else
            "<section class='shopify-section--my-library'><div class='bookshelf-data-container'><product-item><a href='/products/${if (state == "unmatched") "book-other" else book.id}'>Sample audiobook</a><span data-format='audiobook'>Audiobook</span>ISBN: ${if (state == "unmatched") "9781250395634" else "9781250395627"}$action</product-item></div></section>"
        repeat(if (state == "empty") 3 else 1) {
            repository.access.observe(session, book, DownpourAccessStore.LIBRARY_URL, html)
            clock += 1100L
        }
        repository.access.finishAutomaticCheck(book, session)
        compose.setContent { DesignComponent(ThemeMode.LIGHT) { Shell("Downpour") {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(book.title, style = MaterialTheme.typography.headlineSmall)
                Text(book.author)
                if (audioOnDevice) {
                    val saved = Book(id = "sample-local-downpour", title = book.title, author = book.author,
                        sourceId = book.sourceId, sourceBookId = book.id,
                        tracks = listOf(AudioTrack("file:///sample-downpour-fixture.m4b", "Sample.m4b", durationMs = 60_000, managed = true)))
                    BookDetailSourceCard(book, book, "Downpour", false, false, book.sourceUrl, "Download",
                        onMoreResults = {}, onNarrator = {}, onCheckLibrary = {}, onSignIn = {}, onAcquire = {}, onOpenSource = {},
                        suppressAcquisition = true, providerInformationOnly = true,
                        downloadAction = { DownpourBookActions(app, repository, book, saved) })
                } else DownpourBookActions(app, repository, book)
            }
        } } }
        val expected = when (state) {
            "eligible" -> "In your Downpour library. Download available."
            "app-only" -> "In your Downpour library. This edition is app exclusive."
            "signed-out" -> "Sign in to check your Downpour library"
            "empty" -> "Downpour shows an empty library"
            else -> "Downpour ownership not verified"
        }
        compose.onNodeWithText(expected).assertExists()
        if (audioOnDevice) {
            compose.onNodeWithText("USD 19.99").assertIsDisplayed()
            compose.onNodeWithText("Audio is on this device").assertIsDisplayed()
            compose.onNodeWithText("Check library").assertHasClickAction()
            compose.onNodeWithText("Download").assertDoesNotExist()
            compose.onNodeWithText("Buy").assertDoesNotExist()
            capture("gallery-downpour-local-audio", "Audio is on this device", "Downpour source-card component with local audio, retained price and access; duplicate acquisition suppressed")
            return
        }
        capture("gallery-downpour-$state", "Open edition on Downpour", "Downpour $state provider access, constructed visible-page evidence")
    }
    @Test fun downpourSignedOut() = downpour("signed-out")
    @Test fun downpourUnmatched() = downpour("unmatched")
    @Test fun downpourEligible() = downpour("eligible")
    @Test fun downpourAppOnly() = downpour("app-only")
    @Test fun localAudioKeepsDownpourPriceAndAccessWithoutDuplicateAcquisition() = downpour("eligible", audioOnDevice = true)

    @Test fun downpourEmptyShelf() = downpour("empty")

    @Test fun downpourDownloadStates() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        val jobs = listOf(
            TransferJob("sample-kobo-downloading", "Sample · Kobo downloading", "kobo:sample-target~owned-revision~request", TransferKind.HTTP_SET,
                TransferStates.DOWNLOADING, progress = .25f, downloadedBytes = 25_000_000, totalBytes = 100_000_000, originSourceId = "kobo"),
            TransferJob("sample-downloading", "Sample · Downloading", "downpour:sample-download~fixture", TransferKind.HTTP_SET,
                TransferStates.DOWNLOADING, progress = .42f, downloadedBytes = 42_000_000, totalBytes = 100_000_000, originSourceId = "downpour"),
            TransferJob("sample-failed", "Sample · Retry available", "downpour:sample-failed~fixture", TransferKind.HTTP_SET,
                TransferStates.FAILED, error = "Sample expired file link. Obtain a fresh link from Downpour.", originSourceId = "downpour"),
            TransferJob("sample-ready", "Sample · Ready to play", "downpour:sample-ready~fixture", TransferKind.HTTP_SET,
                TransferStates.READY, progress = 1f, downloadedBytes = 100_000_000, totalBytes = 100_000_000, originSourceId = "downpour"))
        val book = Book(id = "sample-ready-book", title = "Sample · Ready to play", author = "Sample Author", acquisitionId = "sample-ready",
            sourceId = "downpour", tracks = listOf(AudioTrack("file:///sample-downpour-fixture.m4b", "Sample.m4b", durationMs = 60_000, managed = true)))
        compose.setContent { DesignComponent(ThemeMode.LIGHT) { Shell("Downloads") {
            DownloadsScreen(jobs, listOf(book), onPlay = {}, onDiscover = {}, onPause = {}, onResume = {}, onCancel = {}, onSelection = { _, _ -> })
        } } }
        capture("gallery-downpour-download-progress", "Sample · Downloading", "Constructed Kobo and Downpour queue rows, sample progress and retry failure; no transfer occurred")
        compose.onNodeWithText("Sample · Ready to play").performScrollTo()
        capture("gallery-downpour-download-ready", "Sample · Ready to play", "Constructed Downpour ready-to-play queue row with a sample local book; file is not playable")
    }

    @Test fun downpourAutomaticHandoff() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        compose.setContent { DesignComponent(ThemeMode.LIGHT) { Shell("Downpour") {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Sample owned audiobook", style = MaterialTheme.typography.headlineSmall)
                Text("Supported provider file · saved download folder")
                DownpourAutomaticFileHandoff("https://www.downpour.com/downloads/fixture-complete.mp3", true,
                    chooseFolder = {}, enqueue = { kotlinx.coroutines.awaitCancellation() }, onQueued = {}, onError = {})
            }
        } } }
        compose.onNodeWithText("Download audio").assertDoesNotExist()
        capture("gallery-downpour-automatic-handoff", "Adding to Downloads…", "Supported owned-file handoff directly queues without a second confirmation, constructed pending operation")
    }

    @Test fun koboCompactShelfDownload() {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val account = object : KoboAccountUi {
            override fun isSignedIn() = true
            override suspend fun beginActivation(): KoboAccountUi.Activation = error("Fixture never signs in")
            override suspend fun pollActivation() = false
            override suspend fun library() = listOf(KoboBackupBook("gallery-compact-owned", "Sample owned audiobook", "Sample Author", "https://storedownloads.kobo.com/fixture?token=inactive"))
            override fun disconnect() = Unit
        }
        val provider = KoboNativeUi(KoboSource(), testAccount = account, repository = app.koboLibrary) {}
        compose.setContent { DesignComponent(ThemeMode.LIGHT) { Shell("Kobo") { provider.Management(PaddingValues(), null, {}, {}) } } }
        compose.onNodeWithText("Download audio").assertIsEnabled()
        capture("gallery-kobo-compact-download", "Download audio", "Compact secondary shelf download action; constructed owned recording, no download started")
    }

}
